import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { Report } from '../src/agent/importer.js';
import { type Call, connect, mcp } from './agent.js';
import { type Browser, TestServer } from './server.js';

type Row = Record<string, unknown> & { id: string };

describe('what an agent can do besides importing', () => {
  let server: TestServer;
  let owner: Browser;
  let call: Call;
  let bank: string;
  let card: string;

  beforeEach(async () => {
    server = await TestServer.start();
    owner = await server.signedIn();
    ({ call } = await mcp(server, (await connect(server, owner)).tokens.access_token));
    bank = (
      await call<Row>('save_account', { name: 'Bank', type: 'BANK_ACCOUNT', last_digits: '1111', opening_balance: '10000' })
    ).id;
    card = (await call<Row>('save_account', { name: 'Card', type: 'CREDIT_CARD', last_digits: '2222' })).id;
  });
  afterEach(() => server.stop());

  const enter = async (rows: Record<string, unknown>[], name = 'list.csv') => {
    const report = await call<Report>('import_file', { file: { name, kind: 'other', account: 'Bank' }, rows });
    expect(report.open).toEqual([]);
    return report;
  };
  const buy = (key: string, date: string, amount: string, text: string, more = {}) => ({
    key,
    type: 'purchase',
    date,
    amount,
    text,
    ...more,
  });
  const list = async (filter = {}) => (await call<{ transactions: Row[] }>('search_transactions', filter)).transactions;

  it('describes the ledger', async () => {
    const overview = await call('get_overview');
    expect(overview).toMatchObject({ reporting_currency: 'INR', time_zone: 'Asia/Kolkata', may_write: true });
    expect(overview['accounts']).toMatchObject([
      { name: 'Bank', balance: '10000' },
      { name: 'Card', amount_owed: '0' },
    ]);
    expect(overview['categories']).toContainEqual(expect.objectContaining({ path: 'Food › Groceries' }));
    const guide = await call<string>('get_import_guide');
    expect(guide).toContain(`BASE=${server.origin}/mcp`);
    // Every tool that the guide names exists.
    const { client } = await mcp(server, (await connect(server, owner)).tokens.access_token);
    const { tools } = await client.listTools();
    const names = tools.map((tool) => tool.name);
    for (const name of guide.match(/\b(get|list|save|import|resolve|retry|update|suggest|undo)_[a-z_]+\b/g) ?? [])
      expect(names).toContain(name);
    expect(tools.every((tool) => (tool.description ?? '').length > 20)).toBe(true);
    expect(JSON.stringify(tools).length).toBeLessThan(60_000); // The agent reads all of it, every time.
  });

  it('changes accounts without losing what it was not told', async () => {
    const changed = await call('save_account', { id: card, due_day: 5, credit_limit: '200000' });
    expect(changed).toMatchObject({ name: 'Card', last_digits: '2222', due_day: 5, credit_limit: '200000' });
    await expect(call('save_account', { name: 'X', type: 'CREDIT_CARD' })).rejects.toThrow('final four card digits');
    await expect(call('save_account', { id: 'nothing' })).rejects.toThrow('There is no account');
  });

  it('puts many purchases in order at once', async () => {
    await enter([
      buy('1', '2026-10-01', '120', 'UPI-CHAI POINT-1'),
      buy('2', '2026-10-02', '140', 'UPI-CHAI POINT-2'),
      buy('3', '2026-10-03', '999', 'POS DECATHLON'),
    ]);
    const { largest } = await call<{ largest: Row[] }>('list_uncategorized');
    expect(largest[0]).toMatchObject({ name: 'Chai Point', transactions: 2, total: '260', no_merchant: true });
    const filter = { text: 'chai point', uncategorized: true };
    const set = { merchant: 'Chai Point', category: 'Food > Snacks', necessity: 'OPTIONAL' };
    await expect(call('update_transactions', { filter, set })).rejects.toThrow('expected_count: 2');
    await expect(call('update_transactions', { filter, set, expected_count: 5 })).rejects.toThrow('Nothing was changed');
    expect(await call('update_transactions', { filter, set, expected_count: 2 })).toEqual({ changed: 2 });
    expect(await list({ merchant: 'Chai Point' })).toMatchObject([{ category: 'Food › Snacks' }, { category: 'Food › Snacks' }]);
    // The next one gets the category by itself.
    await enter([buy('4', '2026-10-09', '160', 'UPI-CHAI POINT-9')], 'later.csv');
    expect(await list({ from: '2026-10-09' })).toMatchObject([{ merchant: 'Chai Point', category: 'Food › Snacks' }]);
    const report = await call('get_report', { from: '2026-10-01', to: '2026-10-31', by: 'category' });
    expect(report).toMatchObject({
      net_spending: '1419',
      groups: [
        { name: 'Uncategorized', net: '999' },
        { name: 'Food', net: '420' },
      ],
    });
  });

  it('counts a refund against its shop among what has no category', async () => {
    await enter([
      buy('1', '2026-10-01', '1000', 'CROMA', { merchant: 'Croma' }),
      { key: '2', type: 'refund', date: '2026-10-05', amount: '100', text: 'CROMA' },
    ]);
    const { largest } = await call<{ largest: Row[] }>('list_uncategorized');
    expect(largest).toMatchObject([{ name: 'Croma', transactions: 2, total: '900' }]);
    expect(largest[0]).not.toHaveProperty('no_merchant');
  });

  it('corrects, splits, itemizes and cancels', async () => {
    await enter([buy('1', '2026-10-01', '500', 'BIG BAZAAR'), buy('2', '2026-10-02', '70', 'WRONG')]);
    const [wrong, good] = await list();
    const id = good?.id ?? '';
    await call('add_items', {
      id,
      items: [{ name: 'Rice', unit_price: '200', quantity: 2 }],
      charges: [{ name: 'Delivery', amount: '100' }],
    });
    await expect(call('add_items', { id, items: [{ name: 'Oil', unit_price: '500' }] })).rejects.toThrow('has items already');
    const split = await call('split_purchase', {
      id,
      shares: [
        { category: 'Groceries', amount: '400' },
        { category: 'Household', amount: '100' },
      ],
    });
    expect(split).toMatchObject({
      split: [{}, {}],
      items: [{ name: 'Rice', quantity: 2, unit_price: '200' }, { name: 'Delivery' }],
    });
    await call('correct_amount', { id, paid: '450', reason: 'Bag returned' });
    await call('cancel_transactions', { ids: [wrong?.id], reason: 'Not ours' });
    expect(server.context.engine().data.source.get(bank)?.balance).toBe(955_000);
    expect(await list({ status: 'CANCELLED' })).toMatchObject([{ id: wrong?.id }]);
    expect((await owner.get('/history')).body).toContain('Not ours');
    await expect(call('cancel_transactions', { ids: ['nothing'], reason: 'x' })).rejects.toThrow('There is no transaction');
  });

  it('finds and joins what belongs together', async () => {
    await enter([
      { key: '1', type: 'other', direction: 'out', date: '2026-10-05', amount: '3000', text: 'NEFT 1' },
      buy('2', '2026-10-06', '450', 'ZOMATO'),
      { key: '3', type: 'refund', date: '2026-10-09', amount: '200', text: 'ZOMATO REFUND' },
    ]);
    await call('import_file', {
      file: { name: 'card.csv', kind: 'other', account: 'Card' },
      rows: [{ key: '1', type: 'other', direction: 'in', date: '2026-10-06', amount: '3000', text: 'CREDIT 2' }],
    });
    await enter([buy('9', '2026-10-06', '450', 'Zomato order')], 'typed twice.csv');
    const found = await call<{
      transfers: { out: Row; in: Row }[];
      refunds_without_purchase: { refund: Row; purchases: Row[] }[];
    }>('suggest_matches');
    const [transfer] = found.transfers;
    const joined = await call('join_transfer', { out_id: transfer?.out.id, in_id: transfer?.in.id });
    expect(joined).toMatchObject({
      type: 'PAYMENT',
      accounts: [{ account: 'Bank' }, { account: 'Card' }],
      imported_from: [{}, {}],
    });
    const [refund] = found.refunds_without_purchase;
    const linked = await call('link_transactions', { id: refund?.refund.id, to: refund?.purchases[0]?.id });
    expect(linked).toMatchObject({ linked: [{ relation: 'Refund of' }] });
  });

  it('merges a payment that is there twice, with its documents', async () => {
    await enter([buy('1', '2026-10-06', '450', 'ZOMATO')]);
    await owner.save('/expenses/new', { title: 'Dinner', amount: '450', sourceId: bank, date: '2026-10-06' });
    const [a, b] = await list();
    const [typed, imported] = a?.['title'] === 'Dinner' ? [a, b] : [b, a];
    await call('add_text_document', {
      name: 'Zomato receipt.eml',
      text: 'Your order',
      with: { kind: 'transaction', id: imported?.id },
    });
    const kept = await call('merge_duplicates', { keep_id: typed?.id, cancel_id: imported?.id });
    expect(kept).toMatchObject({
      title: 'Dinner',
      documents: [{ name: 'Zomato receipt.eml', tag: 'BILL' }],
      imported_from: [{ file: 'list.csv' }],
    });
    expect(await list()).toHaveLength(1);
  });

  it('keeps documents with what they are about', async () => {
    await enter([buy('1', '2026-10-06', '1450', 'CROMA')]);
    const [row] = await list();
    const file = await call<Row>('add_text_document', { name: 'page.html', text: '<h1>Mouse</h1>', tag: 'PRODUCT_PAGE' });
    await call('attach_documents', { ids: [file.id], to: { kind: 'transaction', id: row?.id } });
    await call('tag_documents', { ids: [file.id], tag: 'WARRANTY' });
    expect(await call('get_transaction', { id: row?.id })).toMatchObject({ documents: [{ tag: 'WARRANTY', type: 'text/html' }] });
    const again = await call<Row>('add_text_document', { name: 'copy.html', text: '<h1>Mouse</h1>' });
    expect(again.id).toBe(file.id);
    expect(await list({ without_documents: true })).toEqual([]);
    await expect(call('attach_documents', { ids: ['nothing'], to: { kind: 'account', id: bank } })).rejects.toThrow(
      'does not exist',
    );
  });

  it('plans ahead and checks balances', async () => {
    await enter([buy('1', '2026-10-05', '649', 'NETFLIX', { merchant: 'Netflix', subscription: true })]);
    const [row] = await list();
    await call('save_recurring', { transaction_id: row?.id, frequency: 'MONTHLY' });
    expect(await call('list_records', { kind: 'recurring' })).toMatchObject({
      recurring: [{ title: 'Netflix', amount: '649', next_due: '2026-11-05' }],
    });
    await call('save_budget', { name: 'All', amount: '20000', from: '2026-10-01' });
    expect(await call('list_records', { kind: 'budgets' })).toMatchObject({ budgets: [{ name: 'All', limit: '20000' }] });
    expect(await call('record_balance', { account: '1111', date: '2026-10-31', balance: '9300' })).toEqual({
      ledger: '9351',
      difference: '-51',
    });
    const category = await call<Row>('save_category', { name: 'Pets', parent: 'Shopping' });
    expect(await call('save_category', { name: 'pets', parent: 'Shopping' })).toMatchObject({
      id: category.id,
      note: 'It was there already',
    });
    await call('archive_record', { kind: 'category', id: category.id });
    await expect(call('update_transactions', { ids: [row?.id], set: { category: 'Pets' } })).rejects.toThrow(
      'There is no category "Pets"',
    );
  });

  it('shows the owner who is connected and what came in', async () => {
    await enter([buy('1', '2026-10-05', '649', 'NETFLIX')]);
    const page = (await owner.get('/agents')).body;
    for (const text of ['Claude Code', 'claude mcp add', '1 of 1 file done', 'Reads and changes']) expect(page).toContain(text);
    const [file] = await call<Row[]>('list_import_files');
    await owner.save('/agents/files', {}, `/agents/files/${file?.id}/undo`);
    expect(await list()).toEqual([]);
  });
});
