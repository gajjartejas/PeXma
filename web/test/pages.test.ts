import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { CATEGORY } from '../src/ledger/seed.js';
import { type Browser, formFields, TestServer, text } from './server.js';

/** Uses the site the way a person without JavaScript would: load a page, fill in its form, send it, read the result. */
let server: TestServer;
let web: Browser;
const see = async (path: string): Promise<string> => {
  const page = await web.get(path);
  expect(page.status, `${path}: ${text(page.body).slice(0, 200)}`).toBe(200);
  return text(page.body);
};
const id = (path: string): string => /[0-9a-f-]{36}/.exec(path)?.[0] ?? expect.fail(`No ID in ${path}`);
const event = (type: string): string =>
  server.context.sql.one<{ id: string }>(
    'SELECT id FROM financial_transaction WHERE type = ? ORDER BY created_at DESC, rowid DESC',
    type,
  )?.id ?? expect.fail(`No ${type}`);

let card = '';
let bank = '';
let wallet = '';
let dollars = '';
let expense = '';
let purchase = '';

beforeAll(async () => {
  server = await TestServer.start();
  web = await server.signedIn();
  await web.get('/');
});
afterAll(() => server.stop());

const range = (from: string, to: string) => web.save('/range', { from, to }, '/range');

describe('the reference purchase, entered by hand', () => {
  it('starts empty and asks for an account', async () => {
    expect(await see('/')).toContain('Nothing posted in this range');
    expect(await see('/expenses/new')).toContain('Add an account first');
    expect(await see('/accounts')).toContain('No payment sources yet');
  });

  it('adds accounts and a payment method', async () => {
    card = id(
      await web.save('/accounts/new?type=CREDIT_CARD', {
        name: 'ICICI Amazon Pay',
        lastFour: '4321',
        limit: '200000',
        billDay: '18',
        dueDay: '5',
      }),
    );
    bank = id(await web.save('/accounts/new', { name: 'HDFC Savings', institution: 'HDFC Bank', opening: '50000' }));
    wallet = id(await web.save('/accounts/new?type=DIGITAL_WALLET', { name: 'Amazon Pay balance' }));
    dollars = id(await web.save('/accounts/new', { name: 'Wise USD', currency: 'USD', opening: '500' }));
    await web.save('/methods/new', { name: 'HDFC debit card', type: 'DEBIT_CARD' });
    const page = await see('/accounts');
    for (const word of ['Funds held · INR ₹50,000', 'Funds held · USD US$500', 'ICICI Amazon Pay', '·· 4321', 'Amount owed'])
      expect(page).toContain(word);
  });

  it('refuses a full card number and keeps what was typed', async () => {
    const result = await web.submit('/accounts/new?type=CREDIT_CARD', {
      name: 'Unsafe',
      type: 'CREDIT_CARD',
      lastFour: '4111111111111111',
    });
    expect(result.status).toBe(422);
    expect(formFields(result.body, '/accounts/new')['name']).toEqual(['Unsafe']);
    expect(server.context.engine().data.sources.some((row) => row.name === 'Unsafe')).toBe(false);
  });

  it('adds a purchase with two new items', async () => {
    let page = await web.submit('/expenses/new', {
      action: 'add-item',
      title: 'Amazon accessories',
      amount: '1398',
      sourceId: card,
    });
    expect(page.status).toBe(200);
    page = await web.post('/expenses/new', { ...formFields(page.body, '/expenses/new'), action: 'add-item' });
    const fields = formFields(page.body, '/expenses/new');
    const [mouse = '', keyboard = ''] = fields['line'] ?? [];
    expect(fields['title']).toEqual(['Amazon accessories']);
    const filled = {
      ...fields,
      date: '2026-10-22',
      platformId: 'new',
      merchant: 'Amazon',
      category: CATEGORY.ELECTRONICS,
      necessity: 'IMPORTANT',
      [`${mouse}-name`]: 'Mouse',
      [`${mouse}-price`]: '799',
      [`${keyboard}-name`]: 'Keyboard',
      [`${keyboard}-price`]: '500',
    };
    const wrong = await web.post('/expenses/new', filled);
    expect(wrong.status).toBe(422);
    expect(text(wrong.body)).toContain('Items total ₹1,299 but the amount paid is ₹1,398');
    const saved = await web.post('/expenses/new', { ...filled, [`${keyboard}-price`]: '599' });
    expect(saved.status).toBe(303);
    expense = id(saved.location ?? '');
    // Sending the same form again saves nothing new.
    expect((await web.post('/expenses/new', { ...filled, [`${keyboard}-price`]: '599' })).status).toBe(303);
    expect(server.context.engine().data.events).toHaveLength(1);
    purchase = event('PURCHASE');
    const details = await see(`/expenses/${expense}`);
    for (const word of [
      'Net cost ₹1,398',
      'Mouse',
      'Keyboard',
      '₹599',
      'Items total ₹1,398',
      'Shopping › Electronics ₹1,398',
      'Amazon · 22 Oct 2026',
    ])
      expect(details).toContain(word);
  });

  it('records the ₹5 cashback and shows ₹1,393 everywhere', async () => {
    await web.save(`/cashback/new?purchase=${purchase}`, { amount: '5', date: '2026-10-24' });
    expect(await see(`/expenses/${expense}`)).toMatch(/Net cost ₹1,393 .*Cashback received −₹5/);
    await range('2026-10-01', '2026-10-31');
    const home = await see('/');
    expect(home).toContain('October 2026 · posted, in INR');
    expect(home).toMatch(/Net spending ₹1,393 .*Spent ₹1,398 .*Cashback and refunds −₹5/);
    expect(home).toMatch(/Cashback .*\+₹5/);
    expect(await see(`/accounts/${card}`)).toMatch(/Amount owed ₹1,393 .*Available credit ₹1,98,607/);
  });

  it('finds activity by text, date and filter', async () => {
    expect(await see('/search?q=keyboard')).toContain('2 results');
    expect(await see('/search?q=nothing+here')).toContain('No matches');
    await web.save('/filter', { categories: [CATEGORY.FOOD] });
    expect(await see('/expenses')).toContain('No matching activity');
    await web.save('/filter', { categories: [CATEGORY.SHOPPING], accounts: [card] });
    expect(await see('/expenses')).toContain('Amazon accessories');
    await web.get('/show?clear=all&back=/expenses');
    await web.get('/show?quick=wants&back=/');
    expect(await see('/')).toContain('Net spending ₹0');
    await web.get('/show?quick=all&back=/');
    const bad = await web.submit('/range', { from: '2026-10-31', to: '2026-10-01' });
    expect(text(bad.body)).toContain('To must be on or after From');
  });
});

describe('everything that can happen to a purchase', () => {
  it('edits, archives and restores it', async () => {
    await web.save(`/expenses/${expense}/edit`, { title: 'Desk accessories', description: 'For the office' });
    expect(await see(`/expenses/${expense}`)).toMatch(/Desk accessories .*For the office/);
    await web.save(`/expenses/${expense}`, {}, `/expenses/${expense}/archive`);
    expect(await see('/archived')).toContain('Desk accessories');
    expect(await see('/')).toContain('Net spending ₹1,393');
    await web.save('/archived', {}, `/expenses/${expense}/restore`);
    expect(await see('/archived')).toContain('Nothing archived');
  });

  it('splits it between categories, and the cashback follows', async () => {
    const wrong = await web.submit(`/purchases/${purchase}/split`, {
      'category-0': CATEGORY.ELECTRONICS,
      'amount-0': '700',
      'category-1': CATEGORY.HOUSEHOLD,
      'amount-1': '600',
    });
    expect(text(wrong.body)).toContain('Shares total ₹1,300; they must equal ₹1,398');
    await web.save(`/purchases/${purchase}/split`, {
      'category-0': CATEGORY.ELECTRONICS,
      'amount-0': '699',
      'category-1': CATEGORY.HOUSEHOLD,
      'amount-1': '699',
    });
    expect(await see(`/transactions/${event('CASHBACK')}`)).toMatch(/Electronics ₹2.50 .*Household ₹2.50/);
    const more = await web.submit(`/purchases/${purchase}/split`, { action: 'add' });
    expect(formFields(more.body, `/purchases/${purchase}/split`)['row']).toHaveLength(3);
  });

  it('corrects the payment, refunds part and takes back the reward', async () => {
    await web.save(`/purchases/${purchase}/correct`, { amount: '1388', reason: 'Price adjusted', date: '2026-10-25' });
    expect(await see(`/expenses/${expense}`)).toMatch(/Net cost ₹1,383 .*Corrections −₹10/);
    const tooMuch = await web.submit(`/purchases/${purchase}/refund`, { amount: '5000', date: '2026-10-26' });
    expect(tooMuch.status).toBe(422);
    await web.save(`/purchases/${purchase}/refund`, { amount: '599', date: '2026-10-26', description: 'Returned the keyboard' });
    await web.save(`/transactions/${event('CASHBACK')}/reverse`, { date: '2026-11-03' });
    expect(await see(`/expenses/${expense}`)).toMatch(/Net cost ₹789 .*Cashback taken back \+₹5 .*Refunds −₹599/);
    await range('2026-11-01', '2026-11-30');
    expect(await see('/')).toContain('Net spending ₹5');
    await range('2026-10-01', '2026-10-31');
  });

  it('links and unlinks transactions', async () => {
    await web.save('/cashback/new', { amount: '20', purchaseId: '', sourceId: wallet, date: '2026-10-27' });
    const credit = event('CASHBACK');
    await web.save(`/transactions/${credit}/link-purchase`, { other: purchase });
    expect(await see(`/transactions/${purchase}/links`)).toMatch(/Cashback .*Cashback for this/);
    const link = server.context.engine().data.linksFrom.get(credit)?.[0]?.id ?? '';
    await web.save(`/transactions/${purchase}/links`, {}, `/links/${link}/remove`);
    await web.save(`/purchases/${purchase}/link-cashback`, { other: credit });
    expect(server.context.engine().data.linksFrom.get(credit)?.[0]?.target_transaction_id).toBe(purchase);
    await web.save(`/transactions/${credit}/links`, { other: event('REFUND'), type: 'RELATED_TO' });
    expect((await web.submit(`/transactions/${credit}/links`, {})).status).toBe(422);
  });

  it('keeps receipts with it, shows images safely and removes them', async () => {
    const png = Buffer.from(
      'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==',
      'base64',
    );
    const upload = async (name: string, type: string, content: Buffer | string) => {
      const form = new FormData();
      const page = await web.get(`/attach/EXPENSE/${expense}`);
      form.set('_csrf', formFields(page.body, `/attach/EXPENSE/${expense}`)['_csrf']?.[0] ?? '');
      form.append('files', new Blob([typeof content === 'string' ? content : new Uint8Array(content)], { type }), name);
      return web.request(`/attach/EXPENSE/${expense}`, { method: 'POST', body: form });
    };
    expect((await upload('रसीद.png', 'image/png', png)).status).toBe(303);
    expect((await upload('evil.html', 'text/html', '<script>alert(1)</script>')).status).toBe(303);
    expect((await upload('evil.svg', 'image/svg+xml', '<svg onload="alert(1)"/>')).status).toBe(303);
    const files = server.context.engine().data.attachments;
    expect(files.map((file) => file.file_name)).toContain('रसीद.png');
    for (const file of files) {
      const raw = await web.get(`/attachments/${file.id}/file`);
      expect(raw.headers.get('content-security-policy')).toContain('sandbox');
      expect(raw.headers.get('x-content-type-options')).toBe('nosniff');
      if (file.mime_type !== 'image/png') {
        expect(raw.headers.get('content-type')).toBe('application/octet-stream');
        expect(raw.headers.get('content-disposition')).toMatch(/^attachment/);
      }
      expect(await see(`/attachments/${file.id}`)).toContain('Desk accessories');
      await web.save(`/attachments/${file.id}`, {}, `/attachments/${file.id}/detach/EXPENSE/${expense}`);
    }
    expect(await see(`/expenses/${expense}`)).toContain('No receipts or photos yet');
  });
});

describe('accounts and movements', () => {
  it('moves money without spending, and records a fee', async () => {
    await range('2026-12-01', '2026-12-31');
    await web.save('/transfer', { fromId: bank, toId: dollars, sent: '8500', received: '100', fee: '50', date: '2026-12-05' });
    expect(await see('/')).toContain('Net spending ₹50');
    expect(await see(`/accounts/${dollars}`)).toContain('Balance US$600');
    expect((await web.submit('/transfer', { fromId: bank, toId: bank, sent: '1' })).status).toBe(422);
  });

  it('pays the card', async () => {
    await web.save('/pay-card', { cardId: card, bankId: bank, amount: '100', date: '2026-12-06' });
    expect(await see(`/transactions/${event('PAYMENT')}`)).toContain('adds zero new spending');
    expect(await see('/')).toContain('Net spending ₹50');
  });

  it('posts and cancels pending transactions', async () => {
    await web.save('/transactions/new', {
      type: 'INTEREST',
      sourceId: bank,
      amount: '40',
      status: 'PENDING',
      date: '2026-12-07',
      description: 'Loan interest',
    });
    const interest = event('INTEREST');
    expect(await see('/')).toContain('Net spending ₹50');
    await web.save(`/transactions/${interest}`, { date: '2026-12-08' }, `/transactions/${interest}/post`);
    expect(await see('/')).toContain('Net spending ₹90');
    await web.save('/transactions/new', { type: 'BANK_FEE', sourceId: bank, amount: '9', status: 'PENDING', date: '2026-12-07' });
    const fee = event('BANK_FEE');
    await web.save(`/transactions/${fee}`, {}, `/transactions/${fee}/cancel`);
    expect(await see(`/transactions/${fee}`)).toContain('Cancelled: never changes balances or spending');
  });

  it('compares a snapshot with the ledger', async () => {
    await web.save(`/accounts/${dollars}/snapshots/new`, { balance: '590', date: '2026-12-10', note: 'From the app' });
    expect(await see(`/accounts/${dollars}/snapshots`)).toContain('−US$10 compared with the ledger');
  });

  it('edits and archives accounts and methods', async () => {
    const page = await web.get(`/accounts/${bank}/edit`);
    expect(page.body).toContain('fixed once the account has entries');
    await web.save(`/accounts/${bank}/edit`, { name: 'HDFC Main' });
    await web.save(`/accounts/${wallet}`, {}, `/accounts/${wallet}/archive`);
    expect(await see('/accounts')).toMatch(/HDFC Main .*Archived \(1\)/);
    await web.save(`/accounts/${wallet}`, {}, `/accounts/${wallet}/restore`);
    const method = server.context.engine().data.methods.find((row) => row.type === 'DEBIT_CARD')?.id ?? '';
    await web.save(`/methods/${method}/edit`, { name: 'Debit card' });
    await web.save(`/methods/${method}/edit`, {}, `/methods/${method}/archive`);
    expect(await see('/methods')).toContain('Archived (1)');
  });
});

describe('text from people', () => {
  it('is never treated as HTML', async () => {
    const nasty = `<script>alert(1)</script>"'><img src=x onerror=alert(1)>`;
    const saved = id(
      await web.save('/expenses/new', {
        title: nasty,
        description: nasty,
        amount: '1',
        sourceId: bank,
        date: '2026-12-09',
        platformId: 'new',
        merchant: nasty,
      }),
    );
    for (const path of [
      '/',
      '/expenses',
      `/expenses/${saved}`,
      `/expenses/${saved}/edit`,
      `/search?q=${encodeURIComponent(nasty)}`,
      '/expenses/new',
      '/filter',
    ]) {
      const { body } = await web.get(path);
      expect(body, path).not.toMatch(/<script>alert|<img src=x/);
    }
  });

  it('gives a clear answer for addresses that lead nowhere', async () => {
    for (const path of [
      '/nothing',
      `/expenses/${bank}`,
      '/accounts/x',
      '/transactions/x/reverse',
      `/purchases/${event('PAYMENT')}/refund`,
      '/attach/WRONG/x',
      '/attachments/..%2F..%2Fserver.db/file',
    ]) {
      expect((await web.get(path)).status, path).toBe(404);
    }
  });

  it('refuses a form without its token, and leaves the ledger alone', async () => {
    const before = server.context.engine().data.events.length;
    const fields = formFields((await web.get('/transactions/new')).body, '/transactions/new');
    expect((await web.post('/transactions/new', { ...fields, amount: '5', _csrf: 'wrong' })).status).toBe(403);
    expect((await web.post(`/transactions/${purchase}/cancel`, {})).status).toBe(403);
    expect(server.context.engine().data.events).toHaveLength(before);
  });
});
