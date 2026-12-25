import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdtempSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
import type * as M from '../src/db/model.js';
import { Sql } from '../src/db/sql.js';
import { ExportContents } from '../src/export/contents.js';
import { run } from '../src/export/copy.js';
import type { Manifest } from '../src/export/export.js';
import { Spreadsheets } from '../src/export/spreadsheets.js';
import { CATEGORY } from '../src/ledger/seed.js';
import { newId } from '../src/ledger/writer.js';
import { Engine, isLive } from '../src/reporting/engine.js';
import { Snapshot } from '../src/reporting/snapshot.js';
import { bounds, type DateRange, monthOf } from '../src/time.js';
import { type Fixture, MIGRATIONS } from './fixture.js';
import { cases, Runner } from './scenarios.js';
import { type Browser, TestServer, text } from './server.js';

/** Reads CSV the way a spreadsheet does. */
function parseCsv(csv: string): Record<string, string>[] {
  const rows: string[][] = [[]];
  for (const [, quoted, plain = '', end] of csv.matchAll(/(?:"((?:[^"]|"")*)"|([^,"\r\n]*))(,|\r\n)/g)) {
    rows.at(-1)?.push(quoted?.replaceAll('""', '"') ?? plain);
    if (end !== ',') rows.push([]);
  }
  const [head = [], ...body] = rows.slice(0, -1);
  return body.map((cells) => {
    expect(cells).toHaveLength(head.length);
    return Object.fromEntries(head.map((name, index) => [name, cells[index] ?? '']));
  });
}
const paise = (amount: string | undefined): number => Math.round(Number(amount) * 100);
const added = (rows: Record<string, string>[], column: string): number => rows.reduce((sum, row) => sum + paise(row[column]), 0);

/** Exports a period of a ledger and checks it against what the app shows for the same days. */
function check(ledger: Fixture, period: DateRange | null): { sql: Sql; sheets: Record<string, Record<string, string>[]> } {
  const engine = ledger.engine();
  const contents = new ExportContents(engine.data, period, engine.zone);
  const files = new Spreadsheets(engine, contents, contents.documents()).files();
  const sheets = Object.fromEntries(Object.entries(files).map(([name, lines]) => [name, parseCsv([...lines].join(''))]));
  const everything = { from: '1970-01-01', to: '2099-12-31' };
  const total = engine.total(period ?? everything);
  expect(added(sheets['Transactions.csv'] ?? [], 'Effect on spending (INR)'), 'transactions').toBe(total.net);
  expect(added(sheets['Spending by category.csv'] ?? [], 'Amount (INR)'), 'categories').toBe(total.net);

  const folder = mkdtempSync(join(tmpdir(), 'export-'));
  ledger.sql.run('VACUUM INTO ?', join(folder, 'copy.db'));
  run({
    job: 'prepare',
    from: join(folder, 'copy.db'),
    to: join(folder, 'ledger.db'),
    script: join(MIGRATIONS, period ? 'export-period.sql' : 'export-whole.sql'),
    period: period && bounds(period, engine.zone),
  });
  const sql = new Sql(join(folder, 'ledger.db'));
  expect(sql.all('PRAGMA integrity_check')).toEqual([{ integrity_check: 'ok' }]);
  expect(sql.all('PRAGMA foreign_key_check')).toEqual([]);
  const cut = new Engine(new Snapshot(sql));
  expect(cut.total(period ?? everything)).toEqual(total);
  const closing = Object.fromEntries(cut.data.sources.map((row) => [row.name, row.balance]));
  // Yen and the like have no paise, and are not in these ledgers.
  expect(
    Object.fromEntries((sheets['Accounts.csv'] ?? []).map((row) => [row['Account'], paise(row['Balance at end'])])),
    'balances',
  ).toEqual(closing);
  if (period === null) expect(closing).toEqual(Object.fromEntries(engine.data.sources.map((row) => [row.name, row.balance])));
  const ids = (events: readonly M.Tx[]): string[] => events.map((event) => event.id);
  expect(ids(new ExportContents(cut.data, period, cut.zone).events)).toEqual(ids(contents.events));
  return { sql, sheets };
}

describe('exports of the shared ledgers', () => {
  it.each(cases.scenarios)('$name', (scenario) => {
    const ledger = Runner.play(scenario);
    check(ledger, null);
    const dates = [...new Set(ledger.engine().data.events.map((event) => event.transaction_date.slice(0, 10)))];
    for (const month of new Set(dates.map((date) => date.slice(0, 7)))) check(ledger, monthOf(`${month}-01`));
    for (const date of dates) check(ledger, { from: date, to: date });
  });
});

describe('the ZIP', () => {
  let server: TestServer;
  let web: Browser;
  const png = Buffer.from('89504e470d0a1a0a0000000d49484452', 'hex');
  const secret = 'SEPTEMBER-SECRET';

  async function attach(name: string, content: Buffer) {
    const id = newId();
    const { files, paths } = server.context;
    writeFileSync(join(paths.temp, id), content);
    await files.keep(id, join(paths.temp, id));
    const checksum = createHash('sha256').update(content).digest('hex');
    const type = 'IMAGE' as const;
    return {
      id,
      fileName: name,
      localPath: `attachments/${id}`,
      mimeType: 'image/png',
      type,
      sizeBytes: content.length,
      checksum,
      tag: null,
    };
  }

  async function buy(title: string, date: string, amount: number, files: [string, Buffer][] = []): Promise<string> {
    const { sql, writer } = server.context;
    const id = newId();
    const attachments = [];
    for (const [name, content] of files) attachments.push(await attach(name, content));
    writer.postPurchase({
      expenseId: newId(),
      transactionId: id,
      title,
      date,
      amount,
      currency: 'INR',
      posting: { at: `${date}T06:30:00.000Z`, posted: true },
      sourceId: sql.one<{ id: string }>('SELECT id FROM payment_source')?.id ?? '',
      methodId: null,
      billed: null,
      platformId: null,
      newPlatform: { id: newId(), name: `Shop of ${title}` },
      description: `Note of ${title}`,
      categoryIds: [CATEGORY.ELECTRONICS],
      split: null,
      classification: null,
      isSubscription: null,
      lines: [],
      attachments,
    });
    return id;
  }

  async function download(path: string): Promise<{ folder: string; manifest: Manifest; name: string }> {
    const response = await fetch(server.origin + path, {
      headers: { cookie: [...web.cookies].map(([name, value]) => `${name}=${value}`).join('; ') },
    });
    expect(response.status).toBe(200);
    const folder = mkdtempSync(join(tmpdir(), 'zip-'));
    writeFileSync(join(folder, 'e.zip'), Buffer.from(await response.arrayBuffer()));
    expect(execFileSync('unzip', ['-tq', 'e.zip'], { cwd: folder }).toString()).toContain('No errors');
    execFileSync('unzip', ['-q', 'e.zip', '-d', 'out'], { cwd: folder });
    const manifest = JSON.parse(readFileSync(join(folder, 'out/manifest.json'), 'utf8')) as Manifest;
    for (const file of [manifest.database, ...manifest.documents]) {
      const content = readFileSync(join(folder, 'out', file.path));
      expect([content.length, createHash('sha256').update(content).digest('hex')]).toEqual([file.size, file.sha256]);
    }
    const [, name = ''] = /filename="(.*)"/.exec(response.headers.get('content-disposition') ?? '') ?? [];
    return { folder: join(folder, 'out'), manifest, name };
  }

  beforeAll(async () => {
    server = await TestServer.start();
    web = await server.signedIn();
    const { writer } = server.context;
    writer.saveSource({
      id: newId(),
      name: '=1+1',
      type: 'BANK_ACCOUNT',
      currency: 'INR',
      openingBalance: 1_000_000,
      institution: null,
      lastFour: null,
      creditLimit: null,
      billDay: null,
      dueDay: null,
      description: null,
      status: 'ACTIVE',
    });
    await buy(secret, '2026-09-10', 10_000, [['secret.png', Buffer.from(secret)]]);
    const early = await buy('Phone, "old" one', '2026-09-20', 50_000);
    await buy('चाय / tea ₹', '2026-10-22', 139_850, [
      ['receipt.png', png],
      ['receipt.png', Buffer.concat([png, png])],
    ]);
    writer.recordCashback({
      id: newId(),
      amount: 500,
      posting: { at: '2026-10-25T06:30:00.000Z', posted: true },
      description: null,
      sourceId: server.context.sql.one<{ id: string }>('SELECT id FROM payment_source')?.id ?? '',
      purchaseId: early,
    });
  });
  afterAll(() => server.stop());

  it('holds everything', async () => {
    const { folder, manifest, name } = await download('/export/download?period=all&documents=1');
    expect(name).toMatch(/^expenses-everything-\d{4}-\d{2}-\d{2}\.zip$/);
    expect(manifest).toMatchObject({ format: 'expenses-export', version: 1, madeBy: 'web', ledgerVersion: 5, period: null });
    expect(manifest).toMatchObject({ transactions: 4, currency: 'INR', timeZone: 'Asia/Kolkata', missingFiles: [] });
    expect(readdirSync(join(folder, 'Documents')).sort()).toEqual([
      '2026-09-10 SEPTEMBER-SECRET - secret.png',
      '2026-10-22 चाय tea ₹ - receipt (2).png',
      '2026-10-22 चाय tea ₹ - receipt.png',
    ]);
    // One plain file without a separate journal, as a ledger that never synced.
    expect([...readFileSync(join(folder, 'ledger.db')).subarray(18, 20)]).toEqual([1, 1]);
    const copy = new Sql(join(folder, 'ledger.db'));
    expect(copy.all('SELECT DISTINCT origin FROM sync_change')).toEqual([{ origin: null }]);
    expect(copy.all('SELECT key, value FROM sync_state')).toEqual([{ key: 'applying', value: '0' }]);
    for (const table of ['financial_transaction', 'expense', 'audit_log', 'attachment', 'sync_change'])
      expect(copy.one(`SELECT count(*) AS n FROM ${table}`), table).toEqual(
        server.context.sql.one(`SELECT count(*) AS n FROM ${table}`),
      );
    copy.close();
  });

  it('holds nothing from outside the period', async () => {
    const { folder, manifest, name } = await download('/export/download?period=custom&from=2026-10-01&to=2026-10-31&documents=1');
    expect(name).toBe('expenses-2026-10-01-to-2026-10-31.zip');
    expect(manifest).toMatchObject({ transactions: 2, period: { from: '2026-10-01', to: '2026-10-31' } });
    expect(readdirSync(join(folder, 'Documents'))).toHaveLength(2);
    for (const file of [
      'ledger.db',
      'manifest.json',
      'Transactions.csv',
      'Accounts.csv',
      'Items.csv',
      'Spending by category.csv',
    ])
      expect(readFileSync(join(folder, file)).includes(secret), file).toBe(false);
    // The earlier purchase that the cashback belongs to is there to read, but is no transaction of this period.
    expect(readFileSync(join(folder, 'ledger.db')).includes('Phone, "old" one')).toBe(true);

    const csv = readFileSync(join(folder, 'Transactions.csv'), 'utf8');
    expect(csv.startsWith('\uFEFFDate,Type,Title')).toBe(true);
    const rows = parseCsv(csv.slice(1));
    expect(rows.map((row) => [row['Date'], row['Title'], row['Account'], row['Money out'], row['Money in']])).toEqual([
      ['2026-10-22', 'चाय / tea ₹', "'=1+1", '1398.50', ''],
      ['2026-10-25', 'Cashback', "'=1+1", '', '5.00'],
    ]);
    expect(rows[1]).toMatchObject({
      'Effect on spending (INR)': '-5.00',
      'Linked to': 'Phone, "old" one, 2026-09-20',
      Status: 'Posted',
    });
    expect(rows[0]?.['Documents']).toBe(
      'Documents/2026-10-22 चाय tea ₹ - receipt (2).png; Documents/2026-10-22 चाय tea ₹ - receipt.png',
    );
    const [account] = parseCsv(readFileSync(join(folder, 'Accounts.csv'), 'utf8').slice(1));
    expect(account).toMatchObject({ 'Balance at start': '9400.00', 'Money out': '1398.50', 'Balance at end': '8006.50' });
  });

  it('can leave the documents out, and lists files that never arrived', async () => {
    const without = await download('/export/download?period=all');
    expect(without.manifest).toMatchObject({ documentsIncluded: false, documents: [] });
    expect(readdirSync(without.folder)).not.toContain('Documents');

    const { sql, files } = server.context;
    const id = sql.one<{ id: string }>("SELECT id FROM attachment WHERE file_name = 'secret.png'")?.id ?? '';
    await files.remove(id);
    const { manifest } = await download('/export/download?period=all&documents=1');
    expect(manifest.missingFiles).toEqual([id]);
    expect(manifest.documents).toHaveLength(2);
    // Nothing stays behind.
    await vi.waitFor(() => expect(readdirSync(server.context.paths.temp)).toEqual([]));
  });

  it('shows what the export will hold, and refuses impossible dates', async () => {
    const everything = await web.get('/export');
    expect(text(everything.body)).toMatch(/4 transactions/);
    const month = await web.post('/export', {
      ...{ _csrf: /name="_csrf" value="([^"]+)"/.exec(everything.body)?.[1] ?? '', action: 'refresh', period: 'custom' },
      ...{ from: '2026-10-01', to: '2026-10-31', documents: '1' },
    });
    expect(text(month.body)).toMatch(/2 transactions 2 documents · about \d+ KB/);
    expect(month.body).toContain('/export/download?period=custom&amp;from=2026-10-01&amp;to=2026-10-31&amp;documents=1');
    for (const wrong of ['from=2026-10-31&to=2026-10-01', 'from=2026-13-01&to=2026-10-01', 'from=', ''])
      expect((await web.get(`/export/download?period=custom&${wrong}`)).status, wrong).toBe(422);
    expect((await server.browser().get('/export/download?period=all')).status).toBe(303);
  });

  it('counts only live transactions', () => {
    const engine = server.context.engine();
    expect(new ExportContents(engine.data, null, engine.zone).events.every(isLive)).toBe(true);
  });
});
