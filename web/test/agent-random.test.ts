import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { fileSchema, rowSchema } from '../src/agent/rows.js';
import { coverage } from '../src/agent/status.js';
import { newId } from '../src/ledger/core.js';
import { addDays } from '../src/time.js';
import { TestServer } from './server.js';

/** The same numbers every time, so that a failure can be repeated. */
function random(seed: number) {
  let state = seed;
  const next = (): number => {
    state = (state + 0x6d2b79f5) | 0;
    let t = Math.imul(state ^ (state >>> 15), 1 | state);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
  const int = (from: number, to: number): number => from + Math.floor(next() * (to - from + 1));
  const pick = <T>(list: readonly T[]): T => list[int(0, list.length - 1)] as T;
  return { next, int, pick };
}

interface Line {
  readonly date: string;
  readonly effect: number;
  readonly row: Record<string, unknown>;
}
const SHOPS = ['Swiggy', 'Uber', 'DMart', 'Croma', 'Apollo Pharmacy', 'Ramesh Kumar', 'Chai Point', 'Netflix'];
const START = '2026-01-01';
const END = '2026-08-31';
const rupees = (minor: number): string => (Math.abs(minor) / 100).toFixed(2);

/** What happened in some months, and the documents that tell of it, each in its own words. */
function world(seed: number) {
  const { next, int, pick } = random(seed);
  const accounts = {
    Bank: { type: 'BANK_ACCOUNT', lastFour: '1111', opening: 5_000_000, lines: [] as Line[] },
    Card: { type: 'CREDIT_CARD', lastFour: '2222', opening: 0, lines: [] as Line[] },
    Wallet: { type: 'DIGITAL_WALLET', lastFour: null, opening: 0, lines: [] as Line[] },
  } as const;
  const app: Line[] = [];
  const orders: Record<string, unknown>[] = [];
  let events = 0;
  const reference = (): string => `${int(100_000, 999_999)}${int(100_000, 999_999)}`;
  const amount = (): number => (next() < 0.6 ? pick([20, 50, 100, 500, 1000]) * 100 : int(1100, 450_000));
  const put = (name: keyof typeof accounts, date: string, effect: number, row: Record<string, unknown>): void => {
    if (date <= END) accounts[name].lines.push({ date, effect, row: { date, amount: rupees(effect), ...row } });
  };
  for (let date = START; date <= addDays(END, -6); date = addDays(date, 1)) {
    const day = Number(date.slice(8));
    if (day === 1) {
      events++;
      put('Bank', date, 9_000_000, { type: 'income', text: 'NEFT SALARY ACME' });
    }
    if (day === 8) {
      events++;
      const paid = int(100_000, 900_000);
      put('Bank', date, -paid, { type: 'card_payment', text: 'BILLPAY CARD' });
      put('Card', addDays(date, int(0, 2)), -paid, { type: 'card_payment', text: 'PAYMENT RECEIVED THANK YOU' });
    }
    if (day % 10 === 4) {
      events++;
      const loaded = pick([500, 1000]) * 100;
      const known = next() < 0.5 && { other_account: 'Wallet' };
      put('Bank', date, -loaded, { type: 'transfer', direction: 'out', ...known, text: `UPI-ADD MONEY-${reference()}` });
      put('Wallet', date, loaded, { type: 'transfer', direction: 'in', text: 'Money added' });
    }
    for (let count = int(0, 3); count > 0; count--) {
      events++;
      const [shop, paid, number] = [pick(SHOPS), amount(), reference()];
      put('Bank', date, -paid, {
        type: 'purchase',
        ...(next() < 0.5 && { merchant: shop }),
        text: `UPI-${shop.toUpperCase()}-a@ybl-${number}-PAY`,
      });
      const row = { date, type: 'purchase', merchant: shop, amount: rupees(paid), text: `Paid to ${shop}` };
      app.push({ date, effect: -paid, row: { ...row, ...(next() < 0.7 && { references: [number] }) } });
    }
    if (next() < 0.5) {
      events++;
      put('Card', addDays(date, int(1, 3)), amount(), { type: 'purchase', text: `${pick(SHOPS).toUpperCase()} BANGALORE IND` });
    }
    if (next() < 0.5) {
      events++;
      const shop = pick(['Amazon', 'Flipkart']);
      const paid = int(9900, 300_000);
      put('Card', addDays(date, int(1, 5)), paid, { type: 'purchase', text: `${shop.toUpperCase()} INTERNET PVT MUMBAI` });
      orders.push({
        key: `O${orders.length}`,
        type: 'purchase',
        date,
        amount: rupees(paid),
        merchant: shop,
        ...(next() < 0.7 && { account: '2222' }),
        items: [{ name: `Thing ${int(1, 50)}`, unit_price: rupees(paid) }],
      });
    }
  }

  const files: { file: Record<string, unknown>; rows: Record<string, unknown>[] }[] = [];
  const rowsOf = (lines: readonly Line[]) => lines.map((line, index) => ({ key: String(index), ...line.row }));
  const closing: Record<string, number> = {};
  for (const [name, account] of Object.entries(accounts)) {
    const lines = [...account.lines].sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : 0));
    let balance: number = account.opening;
    for (let month = 1; month <= 8; month++) {
      const from = `2026-0${month}-01`;
      const to = month === 8 ? END : addDays(`2026-0${month + 1}-01`, -1);
      const mine = lines.filter((line) => line.date >= from && line.date <= to);
      const opening = balance;
      balance += mine.reduce((sum, line) => sum + line.effect, 0);
      const about = {
        name: `${name} ${month}`,
        kind: name === 'Bank' ? 'bank_statement' : name === 'Card' ? 'card_statement' : 'payment_app',
        account: name,
      };
      const balances = {
        period: { from, to },
        opening_balance: (opening / 100).toFixed(2),
        closing_balance: (balance / 100).toFixed(2),
      };
      files.push({ file: { ...about, ...(name !== 'Wallet' && balances) }, rows: rowsOf(mine) });
    }
    closing[name] = balance;
    if (name === 'Bank')
      files.push({
        file: { name: 'whole year', kind: 'bank_statement', account: name, period: { from: START, to: END } },
        rows: rowsOf(lines),
      });
  }
  files.push({
    file: { name: 'app 1', kind: 'payment_app', account: 'Bank' },
    rows: rowsOf(app.filter((line) => line.date < '2026-04-16')),
  });
  files.push({
    file: { name: 'app 2', kind: 'payment_app', account: 'Bank' },
    rows: rowsOf(app.filter((line) => line.date >= '2026-04-16')),
  });
  for (const [index, order] of orders.entries()) files.push({ file: { name: `order ${index}`, kind: 'order' }, rows: [order] });
  for (let index = files.length - 1; index > 0; index--) {
    const other = int(0, index);
    const [a, b] = [files[index], files[other]];
    if (a && b) [files[index], files[other]] = [b, a];
  }
  return { accounts, files, events, closing };
}

describe('files in random order', () => {
  it.each([1, 2, 3])(
    'give one payment for each that happened, and the balances of the bank (%i)',
    async (seed) => {
      const server = await TestServer.start({ password: false });
      try {
        const { context } = server;
        const { accounts, files, events, closing } = world(seed);
        for (const [name, account] of Object.entries(accounts))
          context.importer.writer.saveSource({
            id: newId(),
            name,
            type: account.type,
            currency: 'INR',
            openingBalance: 0,
            institution: null,
            lastFour: account.lastFour,
            creditLimit: null,
            billDay: null,
            dueDay: null,
            description: null,
            status: 'ACTIVE',
          });
        for (const { file, rows } of files) {
          const sha256 = createHash('sha256').update(String(file['name'])).digest('hex');
          const report = await context.importer.import(
            { file: fileSchema.parse({ ...file, sha256 }), rows: rows.map((row) => rowSchema.parse(row)) },
            'test',
          );
          expect(report.statement_check?.ok ?? true).toBe(true);
        }
        expect((await context.importer.resolve(null, [])).open).toEqual([]);
        const { data, zone } = context.engine();
        expect(data.events.filter((event) => event.status !== 'CANCELLED')).toHaveLength(events);
        expect(Object.fromEntries(data.sources.map((row) => [row.name, row.balance]))).toEqual(closing);
        for (const account of data.sources) expect(coverage(context, account, zone)?.first_difference ?? null).toBeNull();
      } finally {
        await server.stop();
      }
    },
    30_000,
  );
});
