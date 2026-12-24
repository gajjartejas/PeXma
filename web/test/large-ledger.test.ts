import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterAll, beforeAll, expect, it } from 'vitest';
import { bounds } from '../src/time.js';
import { expectWhole } from './fixture.js';
import { type Browser, TestServer, text } from './server.js';

/** The ledger from shared/large-ledger.sql, which the phone app's tests use too. */
const PURCHASES = 6_000;
let server: TestServer;
let web: Browser;

beforeAll(async () => {
  server = await TestServer.start();
  const script = readFileSync(join(import.meta.dirname, '../../shared/large-ledger.sql'), 'utf8');
  server.context.sql.write(() => server.context.sql.db.exec(script.replaceAll('PURCHASES', String(PURCHASES))));
  web = await server.signedIn();
}, 60_000);
afterAll(() => server.stop());

const sum = (where: string): number =>
  server.context.sql.one<{ n: number }>(
    `SELECT sum(coalesce(v.equivalent_minor, t.amount_minor)) AS n FROM financial_transaction t LEFT JOIN budget_valuation v ON v.transaction_id = t.id WHERE ${where}`,
  )?.n ?? 0;

it('reads and totals every purchase', () => {
  const engine = server.context.engine();
  expectWhole(engine.data, server.context.sql);
  expect(engine.data.events.length).toBe(PURCHASES + PURCHASES / 10);
  const all = engine.total({ from: '2016-12-31', to: '2027-01-01' });
  expect(all.purchases).toBe(sum("t.type = 'PURCHASE'"));
  expect(all.credits).toBe(sum("t.type = 'CASHBACK' AND t.currency = 'INR'")); // Dollar cashback has no value in rupees.
  const march = { from: '2020-03-01', to: '2020-03-31' };
  const [start, end] = bounds(march, engine.zone);
  expect(engine.total(march).purchases).toBe(
    sum(`t.type = 'PURCHASE' AND t.posted_date >= '${start}' AND t.posted_date < '${end}'`),
  );
  expect(engine.search('order 4000').map((row) => row.title)).toEqual(['Merchant 72 order 4000']);
});

it('reads again only what changed', () => {
  const { sql } = server.context;
  const kept = server.context.engine().data;
  const events = [...kept.events];
  const target = events[2_000]?.id ?? '';
  sql.run("UPDATE financial_transaction SET notes = 'Looked at' WHERE id = ?", target);
  const next = server.context.engine().data;
  expect(next).toBe(kept);
  expectWhole(next, sql);
  expect(next.event.get(target)?.notes).toBe('Looked at');
  expect(next.events.filter((event, index) => event !== events[index])).toHaveLength(1);
});

it('keeps every page light and offers the rest', async () => {
  await web.save('/range', { from: '2017-01-01', to: '2026-12-31' }, '/range');
  const { context } = server;
  const [item] = context.engine().data.items;
  const [source] = context.engine().data.sources;
  const [budget] = context.engine().data.budgets;
  for (const path of [
    '/',
    '/expenses',
    '/analytics',
    '/analytics/methods',
    '/archived',
    '/merchants',
    '/items',
    '/history',
    '/conversions',
    '/cashback/new',
    '/budgets',
    '/search?q=order',
    `/items/${item?.id}`,
    `/accounts/${source?.id}`,
    `/budgets/${budget?.id}`,
    `/analytics/category/${budget?.category_id}`,
  ]) {
    const page = await web.get(path);
    expect(page.status, path).toBe(200);
    expect(page.body.length, `${path} has ${page.body.length} characters`).toBeLessThan(250_000);
  }
  const first = await web.get('/expenses');
  const more = /href="([^"]*show=[^"]*)"/.exec(first.body)?.[1]?.replaceAll('&amp;', '&') ?? '';
  expect(text(first.body)).toContain('Showing 100 of');
  expect((await web.get(more)).body.length).toBeGreaterThan(first.body.length * 2);
});
