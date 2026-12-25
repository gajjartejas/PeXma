import { createHash } from 'node:crypto';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { Report } from '../src/agent/importer.js';
import { type Call, connect, mcp } from './agent.js';
import { type Browser, TestServer } from './server.js';

const sha = (text: string): string => createHash('sha256').update(text).digest('hex');
interface Tx {
  id: string;
  date: string;
  type: string;
  status: string;
  title: string;
  amount: string;
  merchant?: string;
  category?: string;
  reference?: string;
  accounts: { account: string; direction: string }[];
  items?: { name: string }[];
  documents?: { id: string }[];
  linked?: { relation: string }[];
}

describe('importing documents', () => {
  let server: TestServer;
  let owner: Browser;
  let call: Call;
  let token: string;
  let accounts: Record<string, string>;

  beforeEach(async () => {
    server = await TestServer.start();
    owner = await server.signedIn();
    ({ call } = await mcp(server, (await connect(server, owner)).tokens.access_token));
    token = (await call<{ token: string }>('get_upload_access')).token;
    accounts = {};
    for (const [name, type, last_digits] of [
      ['HDFC Savings', 'BANK_ACCOUNT', '1111'],
      ['ICICI Card', 'CREDIT_CARD', '2222'],
      ['Paytm Wallet', 'DIGITAL_WALLET', undefined],
    ] as const)
      accounts[name] = (await call<{ id: string }>('save_account', { name, type, ...(last_digits && { last_digits }) })).id;
  });
  afterEach(() => server.stop());

  const send = (name: string, file: Record<string, unknown>, rows: Record<string, unknown>[], more = {}) =>
    call<Report>('import_file', { file: { name, sha256: sha(name), ...file }, rows, ...more });
  const all = async (filter = {}): Promise<Tx[]> =>
    (await call<{ transactions: Tx[] }>('search_transactions', filter)).transactions;
  const one = async (filter: Record<string, unknown>): Promise<Tx> => {
    const [first, ...rest] = await all(filter);
    expect(rest).toEqual([]);
    return call<Tx>('get_transaction', { id: first?.id });
  };
  const balance = (name: string): number => server.context.engine().data.source.get(accounts[name] ?? '')?.balance ?? Number.NaN;

  const bank = (from: string, to: string, opening: string, closing: string) => ({
    kind: 'bank_statement',
    account: '1111',
    period: { from, to },
    opening_balance: opening,
    closing_balance: closing,
  });

  it('counts a purchase once when an order, a payment app and a statement show it, in any order', async () => {
    const order = () =>
      send('amazon.csv', { kind: 'order' }, [
        {
          key: '402-1',
          type: 'purchase',
          date: '2026-10-20',
          amount: '1398',
          account: 'HDFC Savings',
          merchant: 'Amazon',
          title: 'Mouse and keyboard',
          category: 'Shopping > Electronics',
          references: ['402-1234567-1234567'],
          items: [
            { name: 'Mouse', unit_price: '799' },
            { name: 'Keyboard', unit_price: '549' },
          ],
          charges: [{ name: 'Delivery', amount: '80' }],
          discount: '30',
        },
      ]);
    const app = () =>
      send('gpay.pdf', { kind: 'payment_app', account: 'HDFC Savings' }, [
        {
          key: 't9',
          type: 'purchase',
          date: '2026-10-20',
          time: '21:15',
          amount: 1398,
          merchant: 'Amazon',
          references: ['429412345678'],
          text: 'Paid to Amazon',
        },
      ]);
    const statement = () =>
      send('oct.pdf', bank('2026-10-01', '2026-10-31', '5000', '3602'), [
        {
          key: 'r1',
          type: 'purchase',
          date: '2026-10-22',
          amount: '1398.00',
          text: 'UPI-AMAZON PAY-amazon@apl-429412345678-PAY',
        },
      ]);
    for (const steps of [
      [order, app, statement],
      [statement, app, order],
      [app, order, statement],
    ]) {
      const reports: Report[] = [];
      for (const step of steps) reports.push(await step());
      expect(reports.map((r) => [r.saved, r.matched, r.open_total])).toEqual([
        [1, 0, 0],
        [0, 1, 0],
        [0, 1, 0],
      ]);
      const found = await one({ from: '2026-10-01', to: '2026-10-31' });
      expect(found).toMatchObject({
        type: 'PURCHASE',
        status: 'POSTED',
        date: '2026-10-22', // As the bank has it.
        title: 'Mouse and keyboard', // As the order has it.
        merchant: 'Amazon',
        category: 'Shopping › Electronics',
      });
      expect(found.items?.map((item) => item.name)).toEqual(['Mouse', 'Keyboard', 'Delivery']);
      expect(found.reference).toContain('429412345678');
      expect(balance('HDFC Savings')).toBe(360200);
      // Undo everything for the next order of files.
      const files = await call<{ id: string }[]>('list_import_files');
      const undone = await call<{ cancelled: number }>('undo_import', { file_ids: files.map((file) => file.id) });
      expect(undone.cancelled).toBe(1);
      expect(await all()).toEqual([]);
    }
  });

  it('changes nothing when files are sent again, under another name or in pieces', async () => {
    const rows = [1, 2, 3].map((n) => ({
      key: `r${n}`,
      type: 'purchase',
      date: '2026-10-05',
      amount: '20',
      text: `UPI-CHAI STALL-${n}`,
    }));
    const file = bank('2026-10-01', '2026-10-31', '100', '40');
    const first = await send('oct.pdf', file, rows.slice(0, 2), { more: true });
    expect([first.saved, first.status]).toEqual([2, 'partial']);
    const rest = await send('oct.pdf', file, rows);
    expect(rest).toMatchObject({ saved: 1, already: 2, status: 'done', statement_check: { ok: true } });
    const again = await call<Report>('import_file', { file: { ...file, name: 'copy of oct.pdf', sha256: sha('oct.pdf') }, rows });
    expect(again).toMatchObject({ saved: 0, already: 3, file_id: first.file_id });
    // Even when the register of files is lost, a line cannot enter twice.
    server.context.imports.sql.run('DELETE FROM evidence');
    expect(await send('oct.pdf', file, rows)).toMatchObject({ saved: 0, already: 3 });
    expect(await all()).toHaveLength(3);
  });

  it('keeps equal payments apart, and counts overlapping statements once', async () => {
    const line = (key: string, date: string, text: string) => ({ key, type: 'purchase', date, amount: '20', text });
    const october = [
      line('a', '2026-10-05', 'UPI-CHAI-111111111111'),
      line('b', '2026-10-05', 'UPI-CHAI-222222222222'),
      line('c', '2026-10-06', 'UPI-CHAI-333333333333'),
    ];
    await send('oct.pdf', bank('2026-10-01', '2026-10-31', '100', '40'), october);
    const year = await send('year.xlsx', bank('2026-04-01', '2027-03-31', '120', '20'), [
      line('1', '2026-09-05', 'UPI-CHAI-444444444444'),
      ...october.map((row, index) => ({ ...row, key: `x${index}` })),
      line('9', '2026-11-05', 'UPI-CHAI-555555555555'),
    ]);
    expect(year).toMatchObject({ saved: 2, matched: 3, open_total: 0 });
    expect(await all()).toHaveLength(5);
    expect(balance('HDFC Savings')).toBe(2000);
  });

  it('takes statements in any order, and says which months are missing', async () => {
    const month = (n: number, opening: string, closing: string) => {
      const mm = String(n).padStart(2, '0');
      return send(`2026-${mm}.pdf`, bank(`2026-${mm}-01`, `2026-${mm}-28`, opening, closing), [
        { key: '1', type: 'income', date: `2026-${mm}-03`, amount: '1000', text: 'SALARY ACME LTD' },
        { key: '2', type: 'purchase', date: `2026-${mm}-09`, amount: '400', text: 'RENT TO MR RAO' },
      ]);
    };
    await month(6, '3600', '4200');
    expect(balance('HDFC Savings')).toBe(420000);
    await month(3, '1800', '2400');
    const last = await month(2, '1200', '1800');
    expect(last.notes.join()).toContain('Opening balance of HDFC Savings is now ₹1,200');
    const before = await call<{ accounts: { missing: unknown[]; first_difference: unknown }[] }>('get_import_status');
    expect(before.accounts[0]?.missing).toMatchObject([{ from: '2026-03-29', to: '2026-05-31', balance_changed_by: '₹1,200' }]);
    expect(before.accounts[0]?.first_difference).toMatchObject({ file: '2026-06.pdf', difference: '₹1,200' });
    await month(5, '3000', '3600');
    await month(4, '2400', '3000');
    const after = await call<{ accounts: { first_difference: unknown }[] }>('get_import_status', { account: '1111' });
    expect(after.accounts[0]?.first_difference).toBeNull();
    expect(balance('HDFC Savings')).toBe(420000);
  });

  it('notices a statement that was read wrongly', async () => {
    const report = await send('oct.pdf', bank('2026-10-01', '2026-10-31', '5000', '3000'), [
      { key: '1', type: 'purchase', date: '2026-10-02', amount: '1500', text: 'POS CROMA' },
    ]);
    expect(report).toMatchObject({ status: 'partial', statement_check: { ok: false, difference: '−₹500' } });
    const [file] = await call<{ note: string }[]>('list_import_files', { status: 'partial' });
    expect(file?.note).toContain('differ from the balances by −₹500');
  });

  it('makes one transfer of the two sides on two statements', async () => {
    // The bank knows only that money left. The wallet's own statement comes later.
    const out = await send('oct.pdf', bank('2026-10-01', '2026-10-31', '5000', '2500'), [
      { key: '1', type: 'transfer', direction: 'out', date: '2026-10-03', amount: '500', text: 'UPI-ADD MONEY TO WALLET' },
      { key: '2', type: 'card_payment', date: '2026-10-05', amount: '2000', text: 'BILLPAY CREDIT CARD' },
    ]);
    expect(out).toMatchObject({ saved: 0, open_total: 2, status: 'partial', statement_check: { ok: true } });
    await send('paytm.xlsx', { kind: 'payment_app', account: 'Paytm Wallet' }, [
      { key: '7', type: 'transfer', direction: 'in', date: '2026-10-03', amount: '500', text: 'Money added' },
    ]);
    await send(
      'card.pdf',
      {
        kind: 'card_statement',
        account: '2222',
        period: { from: '2026-09-16', to: '2026-10-15' },
        opening_balance: '2000',
        closing_balance: '0',
      },
      [{ key: '1', type: 'card_payment', date: '2026-10-06', amount: '2000', text: 'PAYMENT RECEIVED THANK YOU' }],
    );
    const found = await all();
    expect(found.map((row) => [row.type, row.accounts.length])).toEqual([
      ['PAYMENT', 2],
      ['TRANSFER', 2],
    ]);
    expect([balance('HDFC Savings'), balance('Paytm Wallet'), balance('ICICI Card')]).toEqual([250000, 50000, 0]);
    const files = await call<{ status: string }[]>('list_import_files');
    expect(files.map((file) => file.status)).toEqual(['done', 'done', 'done']);
  });

  it('turns two halves that were entered as other payments into a transfer', async () => {
    await send('paytm.xlsx', { kind: 'payment_app', account: 'Paytm Wallet' }, [
      { key: '7', type: 'income', date: '2026-10-03', amount: '500', text: 'Money received' },
    ]);
    const report = await send('oct.pdf', bank('2026-10-01', '2026-10-31', '5000', '4500'), [
      {
        key: '1',
        type: 'transfer',
        other_account: 'Paytm Wallet',
        direction: 'out',
        date: '2026-10-03',
        amount: '500',
        text: 'PAYTM ADD MONEY',
      },
    ]);
    expect(report.saved).toBe(1);
    expect((await all()).map((row) => row.type)).toEqual(['TRANSFER']);
    expect(balance('Paytm Wallet')).toBe(50000);
    expect((await one({})).accounts).toHaveLength(2);
  });

  it('asks when it cannot tell, and learns from the answer', async () => {
    const order = (key: string, date: string) => ({
      key,
      type: 'purchase',
      date,
      amount: '349',
      merchant: 'Blinkit',
      category: 'Groceries',
      account: '1111',
    });
    await send('oct.pdf', bank('2026-10-01', '2026-10-31', '1000', '302'), [
      { key: '1', type: 'purchase', date: '2026-10-04', amount: '349', text: 'UPI-GROFERS INDIA PRIVATE LTD-PAY' },
      { key: '2', type: 'purchase', date: '2026-10-14', amount: '349', text: 'UPI-GROFERS INDIA PRIVATE LTD-PAY' },
    ]);
    const first = await send('blinkit-1.pdf', { kind: 'order' }, [order('B1', '2026-10-04')]);
    expect(first.open).toHaveLength(1);
    const [candidate] = first.open[0]?.candidates ?? [];
    expect(candidate).toMatchObject({ date: '2026-10-04', title: 'Grofers India' });
    const answer = await call<{ resolved: number }>('resolve_open_lines', {
      lines: [{ file_id: first.file_id, key: 'B1', change: { decision: { same_as: candidate?.id } } }],
    });
    expect(answer.resolved).toBe(1);
    // From now on Grofers is Blinkit.
    expect(await send('blinkit-2.pdf', { kind: 'order' }, [order('B2', '2026-10-14')])).toMatchObject({
      matched: 1,
      open_total: 0,
    });
    const next = await send('nov.pdf', bank('2026-11-01', '2026-11-30', '302', '102'), [
      { key: '1', type: 'purchase', date: '2026-11-04', amount: '200', text: 'UPI-GROFERS INDIA PRIVATE LTD-PAY' },
    ]);
    expect(next.saved).toBe(1);
    expect(await one({ from: '2026-11-01' })).toMatchObject({ merchant: 'Blinkit', category: 'Food › Groceries' });
    expect((await all()).map((row) => [row.date, row.merchant])).toEqual([
      ['2026-11-04', 'Blinkit'],
      ['2026-10-14', 'Blinkit'],
      ['2026-10-04', 'Blinkit'],
    ]);
  });

  it('gives a payment to the line that is closest, whatever came first', async () => {
    const paid = (key: string, date: string) => ({
      key,
      type: 'purchase',
      date,
      amount: '1000',
      merchant: 'Croma',
      text: 'Paid to Croma',
    });
    // The export of the app has two equal payments. Of the statements only the later one is here yet.
    await send('sep.pdf', bank('2026-09-01', '2026-09-30', '4000', '3000'), [
      { key: '1', type: 'purchase', date: '2026-09-01', amount: '1000', text: 'UPI-CROMA-400000000002' },
    ]);
    await send('gpay.pdf', { kind: 'payment_app', account: '1111' }, [paid('a', '2026-08-31'), paid('b', '2026-09-01')]);
    const aug = await send('aug.pdf', bank('2026-08-01', '2026-08-31', '5000', '4000'), [
      { key: '1', type: 'purchase', date: '2026-08-31', amount: '1000', text: 'UPI-CROMA-400000000001' },
    ]);
    expect(aug).toMatchObject({ saved: 0, matched: 1 });
    expect((await all()).map((row) => [row.date, row.reference])).toEqual([
      ['2026-09-01', '400000000002'],
      ['2026-08-31', '400000000001'],
    ]);
    expect(balance('HDFC Savings')).toBe(300000);
  });

  it('lets a reference number decide between two equal payments of one day', async () => {
    const line = (key: string, reference: string) => ({
      key,
      type: 'purchase',
      date: '2026-10-05',
      amount: '100',
      text: `UPI-CHAI-${reference}`,
    });
    const paid = (key: string, more = {}) => ({
      key,
      type: 'purchase',
      date: '2026-10-05',
      amount: '100',
      merchant: 'Chai',
      ...more,
    });
    await send('oct.pdf', bank('2026-10-01', '2026-10-31', '500', '300'), [line('1', '400000000001'), line('2', '400000000002')]);
    for (const reference of ['400000000001', '400000000002']) {
      const app = await send(`gpay ${reference}.pdf`, { kind: 'payment_app', account: '1111' }, [
        paid('a'),
        paid('b', { references: [reference] }),
      ]);
      expect(app).toMatchObject({ saved: 0, open_total: 0 });
      expect(await all()).toHaveLength(2);
      await call('undo_import', { file_ids: [app.file_id] });
    }
  });

  it('does not take a customer number that comes back every month for the same payment', async () => {
    for (const mm of ['08', '09', '10'])
      await send(`${mm}.pdf`, { kind: 'bank_statement', account: '1111' }, [
        { key: '1', type: 'purchase', date: `2026-${mm}-05`, amount: '649', text: 'ACH NETFLIX 987654321098' },
      ]);
    expect(await all()).toHaveLength(3);
  });

  it('keeps an order pending until a statement shows the charge', async () => {
    const row = {
      key: 'F1',
      type: 'purchase',
      date: '2026-10-10',
      amount: '2499',
      merchant: 'Flipkart',
      title: 'Shoes',
      account: '2222',
    };
    await send('flipkart.html', { kind: 'order' }, [row]);
    expect((await one({})).status).toBe('PENDING');
    expect(balance('ICICI Card')).toBe(0);
    await send(
      'card.pdf',
      {
        kind: 'card_statement',
        account: '2222',
        period: { from: '2026-10-01', to: '2026-10-31' },
        opening_balance: '0',
        closing_balance: '2499',
      },
      [{ key: '1', type: 'purchase', date: '2026-10-13', amount: '2499', text: 'FLIPKART INTERNET PVT LTD BANGALORE' }],
    );
    expect(await one({})).toMatchObject({ status: 'POSTED', date: '2026-10-13', title: 'Shoes' });
    expect(balance('ICICI Card')).toBe(249900);
  });

  it('links refunds to their purchase, also when that comes later', async () => {
    await send('oct.pdf', bank('2026-10-01', '2026-10-31', '5000', '5000'), [
      { key: '1', type: 'purchase', date: '2026-10-04', amount: '899', merchant: 'Myntra', text: 'UPI-MYNTRA' },
      { key: '2', type: 'refund', date: '2026-10-12', amount: '899', merchant: 'Myntra', text: 'UPI-REFUND MYNTRA' },
      { key: '3', type: 'refund', date: '2026-10-14', amount: '100', text: 'REFUND FROM ZEPTO' },
      { key: '4', type: 'purchase', date: '2026-10-15', amount: '100', merchant: 'Swiggy', text: 'UPI-SWIGGY' },
    ]);
    const [linked, loose] = [
      await one({ type: 'REFUND', max_amount: '899', min_amount: '899' }),
      await one({ type: 'REFUND', max_amount: '100' }),
    ];
    expect(linked.linked).toMatchObject([{ relation: 'Refund of' }]);
    expect(loose.linked).toBeUndefined();
    expect(await call('get_report', { from: '2026-10-01', to: '2026-10-31', by: 'merchant' })).toMatchObject({
      net_spending: '0',
    });
    await send('zepto.csv', { kind: 'order' }, [
      { key: 'Z', type: 'purchase', date: '2026-09-30', amount: '450', merchant: 'Zepto', account: 'Paytm Wallet' },
    ]);
    const suggested = await call<{ refunds_without_purchase: { purchases: Tx[] }[] }>('suggest_matches');
    expect(suggested.refunds_without_purchase).toHaveLength(1);
  });

  it('puts a refund with its order when the order comes later, and the document too', async () => {
    const references = ['402-7712345-9988776'];
    await send('refund.eml', { kind: 'email' }, [
      { key: '1', type: 'refund', date: '2026-10-12', amount: '599', merchant: 'Amazon', account: '1111', references },
    ]);
    const order = await send('order.html', { kind: 'order' }, [
      { key: '1', type: 'purchase', date: '2026-10-01', amount: '1398', merchant: 'Amazon', references },
    ]);
    expect(order.open).toHaveLength(1);
    const put = await fetch(`${server.origin}/mcp/documents?name=order.html`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${token}` },
      body: 'order.html', // Its SHA-256 is that of the file that was imported.
    });
    expect(put.status).toBe(200);
    await send('oct.pdf', { kind: 'bank_statement', account: '1111' }, [
      { key: '1', type: 'purchase', date: '2026-10-02', amount: '1398', text: 'UPI-AMAZON PAY-1' },
      { key: '2', type: 'refund', date: '2026-10-12', amount: '599', text: 'UPI-AMAZON REFUND' },
    ]);
    expect(await call('retry_open_lines')).toMatchObject({ resolved: 1, open_total: 0 });
    expect(await one({ type: 'PURCHASE' })).toMatchObject({
      linked: [{ relation: 'Refund of this', amount: '599' }],
      documents: [{ tag: 'ORDER' }],
    });
    expect(await all()).toHaveLength(2);
  });

  it('keeps what the owner entered or changed', async () => {
    await owner.save('/expenses/new', {
      title: 'Dinner with Asha',
      amount: '640',
      sourceId: accounts['HDFC Savings'] ?? '',
      date: '2026-10-08',
    });
    const report = await send('oct.pdf', bank('2026-10-01', '2026-10-31', '5000', '4360'), [
      { key: '1', type: 'purchase', date: '2026-10-08', amount: '640', text: 'POS 1234 BARBEQUE NATION' },
    ]);
    expect(report.open).toHaveLength(1); // The words have nothing in common, so it asks.
    const [candidate] = report.open[0]?.candidates ?? [];
    await call('resolve_open_lines', {
      lines: [{ file_id: report.file_id, key: '1', change: { decision: { same_as: candidate?.id } } }],
    });
    expect(await one({})).toMatchObject({ title: 'Dinner with Asha' });
    const undone = await call('undo_import', { file_ids: [report.file_id] });
    expect(undone).toEqual({ cancelled: 0, kept: 1 });
    expect((await one({})).status).toBe('POSTED');
  });

  it('takes files, lines and originals from a script', async () => {
    const auth = { authorization: `Bearer ${token}` };
    const base = `${server.origin}/mcp`;
    const json = async (path: string, body: unknown) => {
      const response = await fetch(base + path, {
        method: 'POST',
        headers: { ...auth, 'content-type': 'application/json' },
        body: JSON.stringify(body),
      });
      return { status: response.status, body: (await response.json()) as Record<string, unknown> };
    };
    const pdf = '%PDF-1.4 the statement';
    const files = [{ sha256: sha(pdf), name: 'HDFC/oct.pdf', size: 22 }];
    expect((await json('/files', { files })).body).toEqual({ new: ['HDFC/oct.pdf'] });
    const rows = [{ key: '1', type: 'fee', date: '2026-10-02', amount: '11.80', text: 'SMS CHARGES' }];
    const sent = await json('/import', { file: { ...files[0], ...bank('2026-10-01', '2026-10-31', '100', '88.20') }, rows });
    expect(sent).toMatchObject({ status: 200, body: { saved: 1, status: 'done' } });
    expect((await json('/files', { files })).body).toEqual({ done: ['HDFC/oct.pdf'] });
    const put = async () =>
      (await (
        await fetch(`${base}/documents?name=HDFC%2Foct.pdf&sha256=${sha(pdf)}`, { method: 'PUT', headers: auth, body: pdf })
      ).json()) as { id: string };
    const document = await put();
    expect(document).toMatchObject({ name: 'oct.pdf', tag: 'STATEMENT', type: 'application/pdf' });
    expect((await put()).id).toBe(document.id);
    expect(server.context.engine().data.source.get(accounts['HDFC Savings'] ?? '')?.attachmentIds).toEqual([document.id]);
    expect(await (await fetch(`${base}/documents/${document.id}`, { headers: auth })).text()).toBe(pdf);
    const wrong = await json('/import', {
      file: { ...files[0], ...bank('2026-10-01', '2026-10-31', '1', '1') },
      rows: [{ key: 'x', type: 'gift', date: '2026-13-01', amount: '1' }],
    });
    expect(wrong.status).toBe(400);
    expect(wrong.body['error']).toMatch(/rows\.0\.type.*rows\.0\.date/);
    expect((await json('/import', { file: { name: 'x', kind: 'bank_statement' }, rows: [] })).status).toBe(422);
    expect((await fetch(`${base}/files`, { method: 'POST', body: '{}' })).status).toBe(401);
  });

  it('undoes a file without touching what other files say', async () => {
    await send('gpay.pdf', { kind: 'payment_app', account: '1111' }, [
      { key: '1', type: 'purchase', date: '2026-10-04', amount: '150', merchant: 'Uber', references: ['429400000001'] },
      { key: '2', type: 'purchase', date: '2026-10-05', amount: '90', merchant: 'Ola', references: ['429400000002'] },
    ]);
    const report = await send('oct.pdf', bank('2026-10-01', '2026-10-31', '500', '350'), [
      { key: '1', type: 'purchase', date: '2026-10-04', amount: '150', text: 'UPI-UBER-429400000001' },
    ]);
    const [, app] = await call<{ id: string; name: string }[]>('list_import_files');
    expect(app?.name).toBe('gpay.pdf');
    expect(await call('undo_import', { file_ids: [app?.id] })).toEqual({ cancelled: 1, kept: 1 });
    expect((await all()).map((row) => row.merchant)).toEqual(['Uber']);
    expect(await call('undo_import', { file_ids: [report.file_id] })).toEqual({ cancelled: 1, kept: 0 });
    expect(await all()).toEqual([]);
    const page = await owner.get('/agents/files');
    expect(page.body).toContain('Undone');
  });
});
