import { createHash, randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { Sql } from '../src/db/sql.js';
import { CATEGORY } from '../src/ledger/seed.js';
import type { LedgerWriter } from '../src/ledger/writer.js';
import { newId } from '../src/ledger/writer.js';
import { Engine } from '../src/reporting/engine.js';
import { Snapshot } from '../src/reporting/snapshot.js';
import { EXAMPLE_IDS } from '../src/sync/example.js';
import { PROTOCOL } from '../src/sync/routes.js';
import { now } from '../src/time.js';
import { dump, Phone } from './phone.js';
import { PASSWORD, TestServer } from './server.js';

const HOUR = 3_600_000;
let server: TestServer;
beforeEach(async () => {
  server = await TestServer.start();
});
afterEach(() => server.stop());

const pause = () => new Promise((resolve) => setTimeout(resolve, 5));

function buy(writer: LedgerWriter, sourceId: string, title: string, amount: number) {
  const transactionId = newId();
  const expenseId = newId();
  writer.postPurchase({
    expenseId,
    transactionId,
    title,
    date: '2026-10-22',
    amount,
    currency: 'INR',
    posting: { at: '2026-10-22T08:00:00.000Z', posted: true },
    sourceId,
    methodId: null,
    billed: null,
    platformId: null,
    newPlatform: null,
    description: null,
    categoryIds: [CATEGORY.ELECTRONICS],
    split: null,
    classification: null,
    isSubscription: null,
    lines: [],
    attachments: [],
  });
  return { transactionId, expenseId };
}

const rename = (writer: LedgerWriter, expenseId: string, title: string): void =>
  writer.editExpense({
    expenseId,
    title,
    date: '2026-10-22',
    platformId: null,
    newPlatform: null,
    categoryIds: [CATEGORY.ELECTRONICS],
    classification: null,
    isSubscription: null,
    description: null,
    status: 'ACTIVE',
  });
const titleOf = (sql: Sql, id: string): string | undefined =>
  sql.one<{ title: string }>('SELECT title FROM expense WHERE id = ?', id)?.title;
const cashback = (writer: LedgerWriter, sourceId: string, purchaseId: string | null): string =>
  writer.recordCashback({
    id: newId(),
    amount: 500,
    posting: { at: '2026-10-24T08:00:00.000Z', posted: true },
    description: null,
    sourceId,
    purchaseId,
  });

/** Syncs until nobody has anything new, as repeated automatic syncs would. */
async function settle(...phones: readonly Phone[]): Promise<void> {
  for (let round = 0; round < 3; round++) for (const phone of phones) await phone.sync();
}
function agree(...phones: readonly Phone[]): void {
  for (const phone of phones) {
    expect(phone.dump()).toBe(dump(server.context.sql));
    expect(phone.sql.all('PRAGMA foreign_key_check')).toEqual([]);
    expect(phone.sql.one("SELECT value FROM sync_state WHERE key = 'applying'")).toEqual({ value: '0' });
  }
  expect(server.context.sql.all('PRAGMA foreign_key_check')).toEqual([]);
}

describe('two phones and a server', () => {
  it('ends with the same ledger and the same totals everywhere', async () => {
    const a = await new Phone(server).connect('A');
    const b = await new Phone(server).connect('B');
    const card = a.account('Card', 'CREDIT_CARD');
    const { transactionId } = buy(a.writer, card, 'Accessories', 139_800);
    cashback(a.writer, card, transactionId);
    await settle(a, b);
    agree(a, b);
    for (const data of [new Snapshot(server.context.sql), new Snapshot(b.sql)]) {
      const engine = new Engine(data);
      expect(engine.total({ from: '2026-10-01', to: '2026-10-31' }).net).toBe(139_300);
      expect(engine.balanceAt(data.source.get(card) ?? expect.fail('No card'), now())).toBe(139_300);
    }
  });

  it('keeps the newest edit, whichever side syncs first', async () => {
    const a = await new Phone(server).connect('A');
    const b = await new Phone(server).connect('B');
    const { expenseId } = buy(a.writer, a.account('Bank', 'BANK_ACCOUNT'), 'First', 1000);
    await settle(a, b);
    rename(a.writer, expenseId, 'Older, from A');
    await pause();
    rename(b.writer, expenseId, 'Newer, from B');
    await settle(b, a); // The newer edit arrives first, and the older one must not replace it.
    expect(titleOf(a.sql, expenseId)).toBe('Newer, from B');
    agree(a, b);

    rename(b.writer, expenseId, 'Older, from B');
    await pause();
    rename(server.context.writer, expenseId, 'Newest, from the web');
    await settle(b, a);
    expect(titleOf(a.sql, expenseId)).toBe('Newest, from the web');
    agree(a, b);

    // Both edits stay in the audit history.
    const history = server.context.sql
      .all<{ after_json: string }>('SELECT new_data AS after_json FROM audit_log WHERE entity_id = ?', expenseId)
      .map((row) => row.after_json)
      .join();
    for (const title of ['Older, from A', 'Newer, from B', 'Older, from B', 'Newest, from the web'])
      expect(history).toContain(title);
  });

  it('carries deleted links to every device', async () => {
    const a = await new Phone(server).connect('A');
    const b = await new Phone(server).connect('B');
    const bank = a.account('Bank', 'BANK_ACCOUNT');
    const { transactionId } = buy(a.writer, bank, 'Shoes', 10_000);
    cashback(a.writer, bank, transactionId);
    await settle(a, b);
    const link = b.sql.one<{ id: string }>('SELECT id FROM transaction_relationship') ?? expect.fail('No link');
    b.writer.unlink(link.id);
    await settle(b, a);
    expect(a.sql.all('SELECT * FROM transaction_relationship')).toEqual([]);
    agree(a, b);
  });

  it('corrects phones whose clock is wrong', async () => {
    const slow = await new Phone(server, -5 * HOUR).connect('Slow');
    const fast = await new Phone(server, 9 * HOUR).connect('Fast');
    const { expenseId } = buy(
      server.context.writer,
      server.context.writer.saveSource({
        id: newId(),
        name: 'Bank',
        type: 'BANK_ACCOUNT',
        currency: 'INR',
        openingBalance: 0,
        institution: null,
        lastFour: null,
        creditLimit: null,
        billDay: null,
        dueDay: null,
        description: null,
        status: 'ACTIVE',
      }),
      'First',
      1000,
    );
    await settle(slow, fast);

    // The slow phone edits last. Its clock says five hours earlier, but its edit is the newest.
    rename(server.context.writer, expenseId, 'Web edit');
    await pause();
    rename(slow.writer, expenseId, 'Slow phone, last');
    slow.sql.run("UPDATE sync_change SET changed_at = ? WHERE kind = 'expense'", new Date(Date.now() - 5 * HOUR).toISOString());
    await settle(slow, fast);
    expect(titleOf(server.context.sql, expenseId)).toBe('Slow phone, last');

    // The fast phone must not win over a later edit just because its clock is ahead.
    rename(fast.writer, expenseId, 'Fast phone, earlier');
    fast.sql.run(
      "UPDATE sync_change SET changed_at = ? WHERE kind = 'expense' AND origin IS NULL",
      new Date(Date.now() + 9 * HOUR).toISOString(),
    );
    await fast.sync();
    await pause();
    rename(server.context.writer, expenseId, 'Web edit, last');
    await settle(slow, fast);
    expect(titleOf(fast.sql, expenseId)).toBe('Web edit, last');
    expect(titleOf(slow.sql, expenseId)).toBe('Web edit, last');
  });

  it('resumes after a lost connection without duplicates', async () => {
    const a = await new Phone(server).connect('A');
    const b = await new Phone(server).connect('B');
    const bank = a.account('Bank', 'BANK_ACCOUNT');
    for (let i = 0; i < 12; i++) buy(a.writer, bank, `Purchase ${i}`, 100 + i);
    await expect(a.sync({ chunk: 5, loseAnswers: true })).rejects.toThrow('Connection lost');
    await expect(a.sync({ chunk: 5, loseAnswers: true })).rejects.toThrow('Connection lost');
    await settle(a, b);
    expect(server.context.sql.all('SELECT id FROM financial_transaction')).toHaveLength(12);
    agree(a, b);
  });

  it('keeps one link when the same cashback was linked to two purchases', async () => {
    const a = await new Phone(server).connect('A');
    const b = await new Phone(server).connect('B');
    const bank = a.account('Bank', 'BANK_ACCOUNT');
    const one = buy(a.writer, bank, 'One', 10_000).transactionId;
    const two = buy(a.writer, bank, 'Two', 20_000).transactionId;
    const credit = cashback(a.writer, bank, null);
    await settle(a, b);
    a.writer.linkCashback(credit, one);
    await pause();
    b.writer.linkCashback(credit, two);
    await settle(b, a, b);
    expect(server.context.sql.all('SELECT target_transaction_id AS target FROM transaction_relationship')).toEqual([
      { target: two },
    ]);
    agree(a, b);

    // And in the other order of arrival.
    const other = cashback(a.writer, bank, null);
    await settle(a, b);
    a.writer.linkCashback(other, one);
    await pause();
    b.writer.linkCashback(other, two);
    await settle(a, b, a);
    expect(
      server.context.sql.all(
        'SELECT target_transaction_id AS target FROM transaction_relationship WHERE source_transaction_id = ?',
        other,
      ),
    ).toEqual([{ target: two }]);
    agree(a, b);
  });

  it('does not let a new installation reset names, currency or time zone', async () => {
    const a = await new Phone(server).connect('A');
    a.writer.saveCategory({
      id: CATEGORY.ELECTRONICS,
      name: 'Gadgets',
      type: 'EXPENSE',
      parentId: null,
      description: null,
    });
    a.writer.saveSetting('reporting_currency', 'EUR');
    await a.sync();
    const fresh = await new Phone(server).connect('New phone');
    await settle(fresh, a);
    expect(new Snapshot(fresh.sql).currency).toBe('EUR');
    expect(server.context.sql.one('SELECT name FROM category WHERE id = ?', CATEGORY.ELECTRONICS)).toEqual({ name: 'Gadgets' });
    agree(a, fresh);
  });

  it('sends nothing back that a device already has', async () => {
    const a = await new Phone(server).connect('A');
    buy(a.writer, a.account('Bank', 'BANK_ACCOUNT'), 'Once', 1000);
    await a.sync();
    expect((await a.sync()).changes).toEqual([]);
    expect(a.sql.all("SELECT * FROM sync_change WHERE origin = 'server' AND kind = 'transaction'")).toEqual([]);
  });

  it('handles a large ledger in pages', async () => {
    const a = await new Phone(server).connect('A');
    const bank = a.account('Bank', 'BANK_ACCOUNT');
    for (let i = 0; i < 500; i++) buy(a.writer, bank, `Purchase ${i}`, 100 + i);
    const b = await new Phone(server).connect('B');
    await settle(a, b);
    agree(a, b);
  });
});

describe('edits made while a sync is running', () => {
  it('are not overwritten by what the sync brings, and win or lose at the next one', async () => {
    const a = await new Phone(server).connect('A');
    const bank = a.account('Bank', 'BANK_ACCOUNT');
    const { expenseId, transactionId } = buy(a.writer, bank, 'First', 1000);
    const credit = cashback(a.writer, bank, null);
    const other = buy(a.writer, bank, 'Other', 2000).transactionId;
    await a.sync();
    rename(server.context.writer, expenseId, 'Web');
    server.context.writer.linkCashback(credit, other);
    await pause();
    await a.sync({
      whileSyncing: () => {
        rename(a.writer, expenseId, 'Phone, later');
        a.writer.linkCashback(credit, transactionId);
      },
    });
    expect(titleOf(a.sql, expenseId)).toBe('Phone, later');
    await settle(a);
    expect(titleOf(server.context.sql, expenseId)).toBe('Phone, later');
    expect(server.context.sql.all('SELECT target_transaction_id AS t FROM transaction_relationship')).toEqual([
      { t: transactionId },
    ]);
    agree(a);
  });

  it('tells a device to send everything again after the server went back to a backup', async () => {
    const a = await new Phone(server).connect('A');
    a.account('Bank', 'BANK_ACCOUNT');
    await a.sync();
    expect(await (await a.call('/api/status?after=999999', null, 'GET')).json()).toMatchObject({
      reset: true,
      protocol: PROTOCOL,
    });
    expect(await (await a.call('/api/status?after=1', null, 'GET')).json()).toMatchObject({ reset: false });
    expect((await a.call('/api/status?after=x', null, 'GET')).status).toBe(400);
  });
});

describe('files', () => {
  it('stores a receipt once, checks it, and gives it to other devices', async () => {
    const a = await new Phone(server).connect('A');
    const bytes = randomBytes(50_000);
    const id = newId();
    const { expenseId } = buy(a.writer, a.account('Bank', 'BANK_ACCOUNT'), 'With receipt', 1000);
    a.writer.attach(
      { kind: 'EXPENSE', id: expenseId },
      {
        id,
        fileName: 'receipt.jpg',
        localPath: 'x',
        mimeType: 'image/jpeg',
        type: 'IMAGE',
        sizeBytes: bytes.length,
        checksum: createHash('sha256').update(bytes).digest('hex'),
        tag: null,
      },
    );
    const send = (body: Buffer, file = id) =>
      fetch(`${server.origin}/api/files/${file}`, {
        method: 'PUT',
        body: new Uint8Array(body),
        headers: { authorization: `Bearer ${a.token}` },
      });
    expect((await send(bytes)).status).toBe(404); // Its record has not been sent yet.
    expect((await a.sync()).wantedFiles).toEqual([id]);
    expect((await send(randomBytes(50_000))).status).toBe(422);
    expect((await a.sync()).wantedFiles).toEqual([id]);
    expect((await send(bytes)).status).toBe(204);
    expect((await a.sync()).wantedFiles).toEqual([]);

    const b = await new Phone(server).connect('B');
    const received = await fetch(`${server.origin}/api/files/${id}`, { headers: { authorization: `Bearer ${b.token}` } });
    expect(Buffer.from(await received.arrayBuffer()).equals(bytes)).toBe(true);
    expect((await send(bytes, '..%2F..%2Fserver.db')).status).toBe(404);
  });
});

describe('who may sync', () => {
  it('needs the password once and a valid token always', async () => {
    const phone = new Phone(server);
    expect((await phone.call('/api/devices', { password: 'wrong', name: 'X' })).status).toBe(401);
    for (const path of ['/api/status?after=0', '/api/changes?after=0'])
      expect((await phone.call(path, null, 'GET')).status).toBe(401);
    expect((await phone.call('/api/changes', { changes: [] })).status).toBe(401);
    await phone.connect();
    await phone.sync();
    server.context.auth.removeDevice(server.context.auth.devices()[0]?.id ?? '');
    await expect(phone.sync()).rejects.toThrow('401');
    expect((await phone.call('/api/files/x', null, 'GET')).status).toBe(401);
  });

  it('lets a device sign itself out', async () => {
    const phone = await new Phone(server).connect();
    expect((await phone.call('/api/devices/current', null, 'DELETE')).status).toBe(204);
    await expect(phone.sync()).rejects.toThrow('401');
  });

  it('does not accept a browser session for the API, or a device token for pages', async () => {
    const browser = await server.signedIn();
    expect(
      (await browser.request('/api/changes', { method: 'POST', body: '{}', headers: { 'content-type': 'application/json' } }))
        .status,
    ).toBe(401);
    const phone = await new Phone(server).connect();
    expect((await phone.call('/', null, 'GET')).url).toMatch(/\/login$/);
  });

  it('deletes only the example ledger, and never what a real record uses', async () => {
    const shared = JSON.parse(readFileSync(join(import.meta.dirname, '../../shared/example-ids.json'), 'utf8')) as Record<
      string,
      string[]
    >;
    expect([...EXAMPLE_IDS].sort()).toEqual(Object.values(shared).flat().sort());

    const { writer, sql } = server.context;
    const [used = '', unused = ''] = shared['payment_source'] ?? [];
    const account = (id: string, name: string) =>
      writer.saveSource({
        id,
        name,
        type: 'BANK_ACCOUNT',
        currency: 'INR',
        openingBalance: 0,
        institution: null,
        lastFour: null,
        creditLimit: null,
        billDay: null,
        dueDay: null,
        description: null,
        status: 'ACTIVE',
      });
    account(used, 'Example in use');
    account(unused, 'Example');
    const real = account(newId(), 'Real');
    buy(writer, used, 'Mine', 1000);
    const example = sql.one<{ id: string }>('SELECT id FROM audit_log WHERE entity_id = ?', unused)?.id ?? '';
    const kept = sql.one<{ id: string }>('SELECT id FROM audit_log WHERE entity_id = ?', real)?.id ?? '';
    const phone = await new Phone(server).connect();
    const remove = async (kind: string, id: string) =>
      phone.call('/api/changes', { changes: [{ kind, id, changedAt: new Date(Date.now() + 1000).toISOString(), data: null }] });
    await pause();
    expect((await remove('payment_source', real)).status).toBe(400);
    expect((await remove('audit', kept)).status).toBe(400);
    expect((await remove('audit', example)).status).toBe(200);
    expect((await remove('payment_source', unused)).status).toBe(200);
    expect(await (await remove('payment_source', used)).json()).toMatchObject({
      changes: [{ id: used, data: { row: { name: 'Example in use' } } }],
    });
    expect(sql.all('SELECT name FROM payment_source ORDER BY name')).toEqual([{ name: 'Example in use' }, { name: 'Real' }]);
    expect(sql.all('PRAGMA foreign_key_check')).toEqual([]);
  });

  it('refuses malformed changes and keeps the ledger as it was', async () => {
    const phone = await new Phone(server).connect();
    const before = dump(server.context.sql);
    const id = newId();
    const change = (data: unknown, kind = 'category') => ({ changes: [{ kind, id, changedAt: now(), data }] });
    const row = {
      id,
      name: 'X',
      parent_id: null,
      type: 'EXPENSE',
      icon: null,
      color: null,
      description: null,
      created_at: now(),
      updated_at: now(),
      archived_at: null,
    };
    const bad: [string, unknown, number][] = [
      ['unknown kind', change({ row, parts: {} }, 'login'), 400],
      ['unknown column', change({ row: { ...row, 'x) VALUES (1); DROP TABLE expense; --': 1 }, parts: {} }), 400],
      ['wrong ID', change({ row: { ...row, id: newId() }, parts: {} }), 400],
      ['missing parent', change({ row: { ...row, parent_id: newId() }, parts: {} }), 409],
      ['deleted account', change(null, 'payment_source'), 400],
      ['wrong time', { changes: [{ kind: 'category', id, changedAt: 'yesterday', data: null }] }, 400],
      ['not a sync request', { hello: 1 }, 400],
    ];
    for (const [name, body, status] of bad) expect((await phone.call('/api/changes', body)).status, name).toBe(status);
    expect(dump(server.context.sql)).toBe(before);
    expect(server.context.sql.one("SELECT value FROM sync_state WHERE key = 'applying'")).toEqual({ value: '0' });
  });

  it('counts wrong passwords from phones too', async () => {
    const phone = new Phone(server);
    const statuses: number[] = [];
    for (let i = 0; i < 11; i++) statuses.push((await phone.call('/api/devices', { password: `guess ${i}`, name: 'X' })).status);
    expect(statuses.at(-1)).toBe(429);
    expect((await server.browser().post('/login', { password: PASSWORD })).status).toBe(429);
  });
});
