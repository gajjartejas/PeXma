import { execFileSync } from 'node:child_process';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { Sql } from '../src/db/sql.js';
import { CATEGORY } from '../src/ledger/seed.js';
import { type Browser, PASSWORD, TestServer, text } from './server.js';

let server: TestServer;
let web: Browser;
let card = '';
let bank = '';
let dollars = '';
let expense = '';
let mouse = '';

const id = (path: string): string => /[0-9a-f-]{36}/.exec(path)?.[0] ?? expect.fail(`No ID in ${path}`);
const see = async (path: string): Promise<string> => {
  const page = await web.get(path);
  expect(page.status, `${path}: ${text(page.body).slice(0, 200)}`).toBe(200);
  return text(page.body);
};
const buy = (title: string, sourceId: string, amount: string, date: string, more: Record<string, string> = {}) =>
  web.save('/expenses/new', { title, sourceId, amount, date, category: CATEGORY.SHOPPING, ...more });

beforeAll(async () => {
  server = await TestServer.start();
  web = await server.signedIn();
  await web.get('/');
  card = id(await web.save('/accounts/new?type=CREDIT_CARD', { name: 'Card', lastFour: '4321' }));
  bank = id(await web.save('/accounts/new', { name: 'Bank', opening: '50000' }));
  dollars = id(await web.save('/accounts/new', { name: 'Dollars', currency: 'USD', opening: '500' }));
  mouse = id(
    await web.save('/items/new', {
      name: 'Mouse',
      company: 'Logitech',
      category: CATEGORY.ELECTRONICS,
      weight: '85',
      weightUnit: 'GRAM',
    }),
  );
  expense = id(await buy('Accessories', card, '1398', '2026-10-22', { platformId: 'new', merchant: 'Amazon' }));
  const purchase = server.context.engine().data.events[0]?.id ?? '';
  await web.save(`/cashback/new?purchase=${purchase}`, { amount: '5', date: '2026-10-24' });
  await web.save('/range', { from: '2026-10-01', to: '2026-10-31' });
});
afterAll(() => server.stop());

describe('analytics', () => {
  it('explains the net amount by week, category and method', async () => {
    const page = await see('/analytics');
    expect(page).toMatch(/Purchases ₹1,398 .*Cashback and refunds −₹5 .*Net spending ₹1,393/);
    expect((await web.get('/analytics')).body).toContain('Net spending by week: ');
    expect(await see(`/analytics/category/${CATEGORY.SHOPPING}`)).toMatch(
      /Net in Shopping ₹1,393 .*Cashback .*−₹5 .*Accessories .*\+₹1,398/,
    );
    expect(await see('/analytics/methods')).toMatch(/Card .*₹1,393 .*Charged to the card/);
  });
});

describe('budgets and conversions', () => {
  it('shows ₹3,607 left of the ₹5,000 shopping budget', async () => {
    const saved = await web.save('/budgets/new', {
      name: 'Shopping',
      amount: '5000',
      categoryId: CATEGORY.SHOPPING,
      start: '2026-01-01',
    });
    expect(await see('/budgets')).toMatch(/Shopping .*₹1,393 of ₹5,000 .*₹3,607 available/);
    expect(await see(saved)).toMatch(/Remaining ₹3,607 .*Net spent ₹1,393 .*Cashback .*−₹5 .*Accessories/s);
    await web.save(`${saved}/edit`, { amount: '1000' });
    expect(await see(saved)).toContain('Over budget by ₹393');
    await web.save(saved, {}, `${saved}/archive`);
    expect(await see('/budgets')).toContain('Archived (1)');
    await web.save(saved, {}, `${saved}/restore`);
    expect((await web.submit('/budgets/new', { name: 'Bad zone', amount: '5', zone: 'Mars/Base' })).status).toBe(422);
  });

  it('waits for the value of a foreign payment, then counts it in its own month', async () => {
    await buy('Domain', dollars, '10', '2026-10-09', { currency: 'USD', category: CATEGORY.DOMAINS });
    expect(await see('/')).toContain('Incomplete: 1 posting has no value in INR yet');
    expect(await see('/conversions')).toMatch(/Domain .*US\$10/);
    const event = server.context.engine().data.events.find((row) => row.currency === 'USD')?.id ?? '';
    await web.save(`/conversions/${event}`, { amount: '850' });
    expect(await see('/conversions')).toContain('Nothing to convert');
    expect(await see('/')).toContain('Net spending ₹2,243');
    expect(await see(`/accounts/${dollars}`)).toContain('Balance US$490');
  });

  it('asks for the billed amount when the card uses another currency', async () => {
    const page = await web.submit('/expenses/new', { action: 'refresh', currency: 'USD', sourceId: bank });
    expect(text(page.body)).toContain('Billed to Bank');
  });
});

describe('recurring payments', () => {
  it('schedules, records a payment once and moves to the next date', async () => {
    const schedule = await web.save('/recurring/new', {
      title: 'Netflix',
      platformId: 'new',
      merchant: 'Netflix',
      amount: '649',
      start: '2026-10-31',
      next: '2026-10-31',
      category: CATEGORY.OTT,
      sourceId: card,
      reminder: '2',
    });
    expect(await see('/recurring')).toMatch(/Netflix .*Monthly · 31 Oct 2026 .*overdue/);
    expect(await see('/')).toMatch(/Due soon .*Netflix .*Was due 31 Oct 2026/);
    expect(await see('/')).toContain('Net spending ₹2,243');
    const before = await web.get(`/expenses/new?recurring=${id(schedule)}`);
    const { formFields } = await import('./server.js');
    const fields = { ...formFields(before.body, '/expenses/new'), amount: '649' };
    expect(fields).toMatchObject({ title: ['Netflix'], date: ['2026-10-31'], sourceId: [card] });
    for (let i = 0; i < 2; i++) expect((await web.post(`/expenses/new?recurring=${id(schedule)}`, fields)).status).toBe(303);
    const page = await see(schedule);
    expect(page).toContain('Next due 30 Nov 2026');
    expect(page).toMatch(/Payments recorded .*Netflix 31 Oct 2026/);
    expect(await see('/')).toContain('Net spending ₹2,892');
    await web.save(schedule, {}, `${schedule}/status/PAUSED`);
    expect(await see(schedule)).toContain('Monthly · Paused');
    await web.save(schedule, {}, `${schedule}/status/ACTIVE`);
    await web.save(`${schedule}/edit`, { frequency: 'CUSTOM', days: '45' });
    expect(await see(schedule)).toContain('Every 45 days');
    expect((await web.submit(`${schedule}/edit`, { reminder: 'soon' })).status).toBe(422);
  });
});

describe('library', () => {
  it('edits categories and refuses a loop', async () => {
    await web.save('/categories/new', { name: 'Gadgets', parentId: CATEGORY.ELECTRONICS, iconKind: 'icon', icon: 'devices' });
    expect(await see('/categories')).toContain('Gadgets');
    const child = server.context.engine().data.categories.find((row) => row.name === 'Gadgets')?.id ?? '';
    expect((await web.submit(`/categories/${CATEGORY.SHOPPING}/edit`, { parentId: child })).status).toBe(422);
    await web.save(`/categories/${child}/edit`, {}, `/categories/${child}/archive`);
    expect(await see('/categories')).toContain('Archived (1)');
  });

  it('edits merchants and finds them', async () => {
    const merchant = server.context.engine().data.platforms.find((row) => row.name === 'Amazon')?.id ?? '';
    await web.save(`/merchants/${merchant}/edit`, { website: 'https://www.amazon.in', name: 'Amazon India' });
    expect(await see('/merchants?q=india')).toMatch(/Amazon India amazon.in · 1 purchase/);
    expect(await see('/merchants?q=zzz')).toContain('No matching merchant');
    expect((await web.submit(`/merchants/${merchant}/edit`, { website: 'javascript:alert(1)' })).status).toBe(422);
    await web.save('/merchants/new', { name: 'Corner shop' });
  });

  it('edits items and keeps their categories', async () => {
    expect(await see(`/items/${mouse}`)).toMatch(/Logitech · Physical .*Weight 85 g/);
    await web.save(`/items/${mouse}/edit`, { name: 'Wireless mouse', size: '10', sizeUnit: 'CENTIMETER' });
    expect(await see('/items?q=wireless')).toContain('Electronics');
    expect((await web.submit(`/items/${mouse}/edit`, { weight: 'heavy' })).status).toBe(422);
  });

  it('tells the story of an expense', async () => {
    const page = await see(`/history?type=Expense&id=${expense}`);
    for (const word of ['Accessories', 'Expense created', 'Transaction created', 'link added', 'Amount'])
      expect(page.toLowerCase()).toContain(word.toLowerCase());
    const all = await see('/history');
    expect(all).toContain('newest first');
    expect(all).not.toMatch(/[0-9a-f]{8}-[0-9a-f]{4}-/);
    expect(await see(`/history?type=x&id=${"' OR 1=1 --"}`)).toContain('No changes recorded');
  });
});

describe('settings', () => {
  it('changes currency, time zone and theme', async () => {
    await web.save('/settings', { currency: 'USD', zone: 'Europe/Berlin' });
    expect(await see('/')).toContain('posted, in USD');
    await web.save('/settings', { currency: 'INR', zone: 'Asia/Kolkata' });
    await web.save('/settings', { theme: 'dark' }, '/settings/theme');
    expect((await web.get('/')).body).toContain('data-theme="dark"');
  });

  it('removes a phone', async () => {
    const { token } = server.context.auth.addDevice('Old phone');
    expect(await see('/settings')).toContain('Old phone');
    const device = server.context.auth.device(token)?.id ?? '';
    await web.save('/settings', {}, `/settings/devices/${device}/remove`);
    expect(server.context.auth.device(token)).toBeUndefined();
  });

  it('downloads a backup that opens as a ledger with its files', async () => {
    const response = await fetch(`${server.origin}/backup`, {
      headers: { cookie: [...web.cookies].map(([name, value]) => `${name}=${value}`).join('; ') },
    });
    expect(response.headers.get('content-disposition')).toMatch(/expenses-backup-\d{4}-\d{2}-\d{2}\.tar\.gz/);
    const folder = mkdtempSync(join(tmpdir(), 'backup-'));
    writeFileSync(join(folder, 'b.tar.gz'), Buffer.from(await response.arrayBuffer()));
    execFileSync('tar', ['-xzf', 'b.tar.gz'], { cwd: folder });
    const copy = new Sql(join(folder, 'ledger.db'));
    expect(copy.one('SELECT count(*) AS n FROM financial_transaction')).toEqual(
      server.context.sql.one('SELECT count(*) AS n FROM financial_transaction'),
    );
    expect(copy.one('PRAGMA integrity_check')).toEqual({ integrity_check: 'ok' });
    copy.close();
  });

  it('follows every link on the site without a broken page', async () => {
    const seen = new Set<string>();
    const queue = ['/'];
    for (let path = queue.shift(); path !== undefined; path = queue.shift()) {
      const key = path.replace(/([?&])back=[^&]*/, '');
      if (seen.has(key) || /^\/(backup|export\/download)/.test(path) || path.startsWith('/show')) continue;
      seen.add(key);
      const page = await web.get(path);
      expect(page.status, path).toBe(200);
      if (path.includes('/file')) continue;
      expect(text(page.body), path).not.toMatch(/undefined|NaN|\[object|Invalid Date/);
      expect((page.body.match(/<h1>/g) ?? []).length, path).toBe(1);
      for (const [, href = ''] of page.body.matchAll(/<a\b[^>]*href="([^"#][^"]*)"/g)) queue.push(href.replace(/&amp;/g, '&'));
    }
    expect(seen.size).toBeGreaterThan(80);
  });

  it('changes the password, signs other browsers out, and signs out', async () => {
    const other = await server.signedIn();
    const next = 'a brand new password';
    expect((await web.submit('/settings/password', { current: 'wrong', password: next, repeat: next })).status).toBe(422);
    expect((await web.submit('/settings/password', { current: PASSWORD, password: 'short', repeat: 'short' })).status).toBe(422);
    await web.save('/settings/password', { current: PASSWORD, password: next, repeat: next });
    expect((await other.get('/')).status).toBe(303);
    expect((await web.get('/')).status).toBe(200);
    expect(await web.save('/more', {}, '/logout')).toBe('/login');
    expect((await web.get('/')).status).toBe(303);
  });
});
