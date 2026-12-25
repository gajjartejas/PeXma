import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import type { Report } from '../src/agent/importer.js';
import { type Call, connect, mcp } from './agent.js';
import { TestServer } from './server.js';

interface Group {
  name: string;
  net?: string;
  amount?: string;
  before?: string;
  change?: string;
  transactions: number;
}
interface Answer extends Record<string, unknown> {
  net_spending: string;
  groups: Group[];
  filter_meant: Record<string, unknown>;
}
const NOVEMBER = { from: '2026-11-01', to: '2026-11-30' };
const LAST_YEAR = { from: '2025-01-01', to: '2025-12-31' };
const THIS_YEAR = { from: '2026-01-01', to: '2026-12-31' };
const AUTUMN = { from: '2026-09-01', to: '2026-11-30' };

/** The questions of the owner, asked through the real server. Every total is worked out by hand from the lines below. */
describe('what an agent can answer', () => {
  let server: TestServer;
  let call: Call;

  const enter = async (account: string, rows: Record<string, unknown>[], name = account) => {
    const report = await call<Report>('import_file', {
      file: { name: `${name}.csv`, kind: 'other', account },
      rows: rows.map((row, index) => ({ key: `${index + 1}`, type: 'purchase', ...row })),
    });
    expect(report.open).toEqual([]);
  };
  const ask = (args: Record<string, unknown>) => call<Answer>('get_report', args);
  const list = (answer: Answer) => answer.groups.map((row) => [row.name, row.net ?? row.amount]);

  beforeAll(async () => {
    server = await TestServer.start();
    const { tokens } = await connect(server, await server.signedIn());
    ({ call } = await mcp(server, tokens.access_token));
    await call('save_account', { name: 'HDFC Bank', type: 'BANK_ACCOUNT', last_digits: '1111', opening_balance: '500000' });
    await call('save_account', { name: 'ICICI Amazon Pay', type: 'CREDIT_CARD', last_digits: '4002' });
    await call('save_account', { name: 'HDFC Regalia', type: 'CREDIT_CARD', last_digits: '2222' });
    await call('save_account', { name: 'PPF SBI', type: 'PPF', opening_balance: '0' });
    await call('save_category', { name: 'Skin care', parent: 'Health' });
    const food = 'Food > Restaurants';
    await enter('4002', [
      { date: '2026-11-03', amount: '600', text: 'SWIGGY', merchant: 'Swiggy', category: food },
      { date: '2026-11-05', amount: '1000', text: 'AMAZON IN', merchant: 'Amazon', category: 'Electronics' },
      { date: '2026-10-05', amount: '450', text: 'SWIGGY', merchant: 'Swiggy' },
      { date: '2025-11-05', amount: '300', text: 'SWIGGY', merchant: 'Swiggy' },
      {
        date: '2025-03-10',
        amount: '1050',
        text: 'AMAZON IN',
        merchant: 'Amazon',
        items: [
          { name: 'Cetaphil Face Wash', unit_price: '300', category: 'Skin care' },
          { name: 'Wireless mouse', unit_price: '700', category: 'Electronics' },
        ],
        charges: [{ name: 'Delivery', amount: '50' }],
      },
    ]);
    await enter('2222', [
      { date: '2026-11-07', amount: '400', text: 'ZOMATO', merchant: 'Zomato', category: food },
      { date: '2026-11-09', amount: '100', text: 'ZOMATO REFUND', merchant: 'Zomato', type: 'refund' },
      { date: '2026-11-10', amount: '500', text: 'AMAZON FRESH', merchant: 'Amazon Fresh', category: 'Groceries' },
      { date: '2026-11-12', amount: '250', text: 'POS AMAZON SELLER SERV', title: 'Marketplace' },
      { date: '2025-06-01', amount: '800', text: 'NYKAA', merchant: 'Nykaa', category: 'Skin care' },
      { date: '2025-07-01', amount: '350', text: 'APOLLO PHARMACY', title: 'Sunscreen' },
      { date: '2026-07-01', amount: '900', text: 'NYKAA', merchant: 'Nykaa' },
    ]);
    const service = 'Transportation > Maintenance';
    await enter('1111', [
      { date: '2026-11-02', amount: '999', text: 'UPI DMART', merchant: 'DMart', category: 'Groceries' },
      { date: '2026-09-04', amount: '5000', text: 'UPI RAHUL SHARMA', title: 'Rahul Sharma', type: 'other', direction: 'out' },
      { date: '2026-11-04', amount: '2000', text: 'UPI RAHUL SHARMA', title: 'Rahul Sharma', type: 'other', direction: 'out' },
      { date: '2026-10-20', amount: '1000', text: 'UPI RAHUL SHARMA', title: 'Rahul Sharma', type: 'other', direction: 'in' },
      { date: '2026-02-11', amount: '2400', text: 'HONDA SERVICE CENTRE', title: 'Honda service', category: service },
      { date: '2026-08-15', amount: '800', text: 'UPI RAJU', title: 'Bike chain and service', category: service },
      { date: '2025-08-15', amount: '1800', text: 'HONDA SERVICE CENTRE', title: 'Honda service', category: service },
      {
        date: '2026-11-15',
        amount: '943.82',
        text: 'AIRTEL AIR FIBER',
        merchant: 'Airtel',
        subscription: true,
        category: 'Bills & utilities',
      },
      { date: '2026-11-16', amount: '299', text: 'AIRTEL PREPAID', merchant: 'Airtel', title: 'Mobile recharge' },
      { date: '2026-10-15', amount: '943.82', text: 'AIRTEL AIR FIBER', merchant: 'Airtel', subscription: true },
    ]);
    for (const [key, date] of [
      ['1', '2026-10-05'],
      ['2', '2026-11-05'],
    ])
      for (const [account, other, direction] of [
        ['HDFC Bank', 'PPF SBI', 'out'],
        ['PPF SBI', 'HDFC Bank', 'in'],
      ])
        await call('import_file', {
          file: { name: `${account} ${date}.csv`, kind: 'other', account },
          rows: [{ key, type: 'transfer', other_account: other, direction, date, amount: '12500', text: 'NEFT 77' }],
        });
  });
  afterAll(() => server.stop());

  it('credit card spending last month without Amazon', async () => {
    const card = { ...NOVEMBER, account: 'CREDIT_CARD' };
    expect((await ask(card)).net_spending).toBe('2650');
    const answer = await ask({ ...card, exclude: { merchant: 'amazon*', text: 'amazon' }, by: 'merchant' });
    expect(answer).toMatchObject({ net_spending: '900', spent: '1000', refunds_and_cashback: '100' });
    expect(list(answer)).toEqual([
      ['Swiggy', '600'], // Paid with the Amazon Pay card, and still not a purchase from Amazon.
      ['Zomato', '300'], // Its refund was for a part, so nothing links the two.
    ]);
    expect(answer.filter_meant).toMatchObject({
      accounts: ['HDFC Regalia', 'ICICI Amazon Pay'],
      excluded: { merchants: ['Amazon', 'Amazon Fresh'] },
    });
    expect((await ask({ ...card, exclude: { text: 'amazon' } })).net_spending).toBe('900');
    // With one name only, it says which other merchants it did not take that for. The marketplace line is Amazon's too.
    const one = await ask({ ...card, exclude: { merchant: 'Amazon' } });
    expect(one).toMatchObject({ net_spending: '1400', filter_meant: { similar_merchants_not_meant: ['Amazon Fresh'] } });
  });

  it('skin care last year, also inside mixed orders', async () => {
    const answer = await ask({ ...LAST_YEAR, category: 'skincare', by: 'merchant' });
    // 300 of 1000 in the order, with the same part of its delivery charge.
    expect(list(answer)).toEqual([
      ['Nykaa', '800'],
      ['Amazon', '315'],
    ]);
    const missed = await ask({ ...LAST_YEAR, uncategorized: true, text: ['skin care', 'sunscreen', 'face wash'], by: 'payee' });
    expect(list(missed)).toEqual([['Sunscreen', '350']]);
    const items = await ask({ ...LAST_YEAR, item: ['face wash', 'sunscreen'], by: 'item' });
    expect(items.net_spending).toBe('650');
    expect(items.groups[1]).toMatchObject({ name: 'Cetaphil Face Wash', net: '300' });
    const found = await call<{ transactions: Record<string, unknown>[] }>('search_transactions', {
      ...LAST_YEAR,
      item: 'face wash',
    });
    expect(found).toMatchObject({ net_spending: '300', transactions: [{ amount: '1050', part_that_matches: '300' }] });
  });

  it('money sent to a friend and into PPF in three months', async () => {
    const sent = await ask({ ...AUTUMN, counting: 'money_out', type: ['OTHER', 'TRANSFER', 'INVESTMENT'], by: 'payee' });
    expect(list(sent)).toEqual([
      ['PPF SBI', '25000'],
      ['Rahul Sharma', '7000'],
    ]);
    const friend = await call('search_transactions', { ...AUTUMN, text: 'rahul' });
    expect(friend).toMatchObject({ total: 3, money_out: '7000', money_in: '1000', net_spending: '0' });
    const ppf = await ask({ ...AUTUMN, account: 'PPF', counting: 'money_in', by: 'month' });
    expect(ppf.groups).toMatchObject([
      { name: '2026-10', amount: '12500' },
      { name: '2026-11', amount: '12500' },
    ]);
    expect(await call('get_balances', { dates: ['2026-10-31', '2026-11-30'], account: 'ppf' })).toMatchObject({
      accounts: [{ account: 'PPF SBI', balance: { '2026-10-31': '12500', '2026-11-30': '25000' } }],
    });
  });

  it('where to spend less', async () => {
    const months = { ...NOVEMBER, compare_with: { from: '2026-10-01', to: '2026-10-31' } };
    const answer = await ask({ ...months, by: 'merchant' });
    expect(answer.groups.find((row) => row.name === 'Swiggy')).toMatchObject({
      net: '600',
      before: '450',
      change: '150',
      change_percent: '33.3%',
    });
    expect(list(await ask({ ...NOVEMBER, by: 'subscription' }))).toEqual([
      ['Not a subscription', '3948'],
      ['Subscription', '943.82'],
    ]);
    expect((await ask({ ...NOVEMBER, by: 'necessity' })).groups.length).toBeGreaterThan(0);
  });

  it('bike service this year', async () => {
    const text = ['bike service', 'honda service'];
    const answer = await ask({ ...THIS_YEAR, text, compare_with: LAST_YEAR, by: 'payee' });
    expect(answer).toMatchObject({ net_spending: '3200', transactions: 2, before: '1800', change: '1400' });
    expect((await ask({ ...THIS_YEAR, category: 'Maintenance' })).net_spending).toBe('3200');
  });

  it('the Airtel AirFiber subscription last month', async () => {
    for (const text of ['airtel airfiber', 'Airtel Air Fiber', 'airtel air-fiber'])
      expect(await call('search_transactions', { ...NOVEMBER, text })).toMatchObject({ total: 1, net_spending: '943.82' });
    expect((await ask({ ...NOVEMBER, merchant: 'Airtel' })).net_spending).toBe('1242.82');
    expect((await ask({ ...NOVEMBER, merchant: 'Airtel', subscription: true })).net_spending).toBe('943.82');
  });

  it('what went up between two years', async () => {
    const answer = await ask({ ...THIS_YEAR, compare_with: LAST_YEAR, by: 'subcategory' });
    const changes = answer.groups.map((row) => Number(row.change));
    expect(changes).toEqual([...changes].sort((a, b) => b - a));
    expect(answer.groups.find((row) => row.name === 'Transportation › Maintenance')).toMatchObject({
      net: '3200',
      before: '1800',
    });
    const table = await ask({ from: '2025-01-01', to: '2026-12-31', by: 'subcategory', across: 'year' });
    expect(table.groups.find((row) => row.name === 'Health › Skin care')).toMatchObject({
      by_year: { '2025': '1115', '2026': '900' },
    });
  });

  it('splits an order among the categories of its items, unless the owner chose one', async () => {
    const order = (key: string, title: string) => ({
      file: { name: `${title}.json`, kind: 'order', account: '1111' },
      rows: [
        {
          key,
          type: 'purchase',
          date: '2024-05-10',
          amount: key === '1' ? '900' : '1300',
          merchant: 'Flipkart',
          items: [
            { name: `${title} sunscreen`, unit_price: '300', category: 'Skin care' },
            { name: `${title} bucket`, unit_price: key === '1' ? '600' : '1000' },
          ],
        },
      ],
    });
    await enter(
      '1111',
      [
        { date: '2024-05-11', amount: '900', text: 'FLIPKART', merchant: 'Flipkart', category: 'Household' },
        { date: '2024-05-11', amount: '1300', text: 'FLIPKART', merchant: 'Flipkart', category: 'Household' },
      ],
      'may 2024',
    );
    const { transactions } = await call<{ transactions: { id: string }[] }>('search_transactions', {
      min_amount: 1300,
      merchant: 'Flipkart',
    });
    await call('update_transactions', { ids: transactions.map((row) => row.id), set: { category: 'Entertainment' } });
    expect(await call('import_file', order('1', 'First'))).toMatchObject({ matched: 1 });
    expect(await call('import_file', order('2', 'Second'))).toMatchObject({ matched: 1 });
    expect(list(await ask({ merchant: 'Flipkart', by: 'subcategory' }))).toEqual([
      ['Entertainment', '1300'],
      ['Shopping › Household', '600'],
      ['Health › Skin care', '300'],
    ]);
  });

  it('does not take one part of a mixed order for the usual category of a shop', async () => {
    const items = [
      { name: 'Lip balm', unit_price: '200', category: 'Skin care' },
      { name: 'T-shirt', unit_price: '500', category: 'Clothing' },
    ];
    await enter('1111', [{ date: '2023-05-10', amount: '700', text: 'MYNTRA', merchant: 'Myntra', items }], 'may 2023');
    await enter('1111', [{ date: '2023-06-10', amount: '900', text: 'MYNTRA', merchant: 'Myntra' }], 'june 2023');
    expect(list(await ask({ merchant: 'Myntra', by: 'subcategory' }))).toEqual([
      ['Uncategorized', '900'],
      ['Shopping › Clothing', '500'],
      ['Health › Skin care', '200'],
    ]);
  });

  it('counts exactly what the screens count', async () => {
    const engine = server.context.engine();
    for (const range of [NOVEMBER, LAST_YEAR, THIS_YEAR]) {
      const total = engine.total(range);
      for (const by of ['category', 'merchant', 'payee', 'item', 'account', 'month', 'weekday', 'payment_method', 'type']) {
        const answer = await ask({ ...range, by });
        expect(Number(answer.net_spending) * 100).toBeCloseTo(total.net);
        expect(answer.groups.reduce((sum, row) => sum + Number(row.net), 0) * 100).toBeCloseTo(total.net);
      }
      const lines = engine.byCategory(range).map((row) => [row.id === null ? 'Uncategorized' : row.name, row.net / 100]);
      const mine = (await ask({ ...range, by: 'category' })).groups.map((row) => [row.name, Number(row.net)]);
      expect(new Map(mine as [string, number][])).toEqual(new Map(lines as [string, number][]));
    }
  });

  it('refuses what it does not understand instead of leaving it out', async () => {
    await expect(ask({ ...NOVEMBER, without: 'Amazon' })).rejects.toThrow('without');
    await expect(ask({ ...NOVEMBER, exclude: { shop: 'Amazon' } })).rejects.toThrow('shop');
    await expect(ask({ ...NOVEMBER, merchant: 'Nowhere' })).rejects.toThrow('There is no merchant "Nowhere"');
    await expect(ask({ ...NOVEMBER, category: 'Yachts' })).rejects.toThrow('There is no category "Yachts"');
    await expect(ask({ ...NOVEMBER, account: 'Swiss' })).rejects.toThrow('No account matches "Swiss"');
  });

  it('a short word starts a word', async () => {
    for (const [text, total] of [
      ['ama', 4],
      ['zon', 0],
    ] as const)
      expect(await call('search_transactions', { from: '2025-01-01', to: '2026-12-31', text })).toMatchObject({ total });
  });

  it('reads stored documents', async () => {
    const saved = await call<{ id: string }>('add_text_document', { name: 'note.txt', text: 'Warranty until 2028' });
    const { tokens } = await connect(server, await server.signedIn(), 'read');
    const { client } = await mcp(server, tokens.access_token);
    const result = await client.callTool({ name: 'read_document', arguments: { id: saved.id } });
    expect(result.content).toMatchObject([{ text: expect.stringContaining('note.txt') }, { text: 'Warranty until 2028' }]);
    expect((await client.listTools()).tools.map((tool) => tool.name)).not.toContain('add_text_document');
  });
});
