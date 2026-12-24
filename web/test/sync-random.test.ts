import { afterEach, beforeEach, expect, it } from 'vitest';
import type { Sql } from '../src/db/sql.js';
import { LedgerError } from '../src/ledger/core.js';
import { CATEGORY } from '../src/ledger/seed.js';
import { type LedgerWriter, newId } from '../src/ledger/writer.js';
import { Engine } from '../src/reporting/engine.js';
import { Snapshot } from '../src/reporting/snapshot.js';
import { expectWhole } from './fixture.js';
import { dump, Phone } from './phone.js';
import { TestServer } from './server.js';

let server: TestServer;
beforeEach(async () => {
  server = await TestServer.start();
});
afterEach(() => server.stop());

/** A small repeatable random generator (mulberry32), so a failing run can be repeated from its seed. */
function random(seed: number): (below: number) => number {
  let state = seed;
  return (below) => {
    state = (state + 0x6d2b79f5) | 0;
    let t = Math.imul(state ^ (state >>> 15), 1 | state);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return Math.floor((((t ^ (t >>> 14)) >>> 0) / 2 ** 32) * below);
  };
}

function step(sql: Sql, writer: LedgerWriter, pick: (below: number) => number): void {
  const any = (query: string): string | undefined => {
    const rows = sql.all<{ id: string }>(query);
    return rows[pick(Math.max(1, rows.length))]?.id;
  };
  const source = any("SELECT id FROM payment_source WHERE status = 'ACTIVE' ORDER BY id");
  const purchase = any("SELECT id FROM financial_transaction WHERE type = 'PURCHASE' ORDER BY id");
  const credit = any("SELECT id FROM financial_transaction WHERE type = 'CASHBACK' ORDER BY id");
  const expense = any('SELECT id FROM expense ORDER BY id');
  const link = any('SELECT id FROM transaction_relationship ORDER BY id');
  const posting = { at: `2026-10-${String(1 + pick(28)).padStart(2, '0')}T08:00:00.000Z`, posted: pick(5) > 0 };
  const common = { id: newId(), amount: 100 * (1 + pick(500)), posting, description: null };
  const categories = Object.values(CATEGORY);
  const category = categories[pick(categories.length)] ?? CATEGORY.ELECTRONICS;
  switch (pick(12)) {
    case 0:
    case 1:
    case 2:
      if (source)
        writer.postPurchase({
          ...common,
          expenseId: newId(),
          transactionId: common.id,
          title: `Purchase ${pick(1000)}`,
          date: posting.at.slice(0, 10),
          currency: 'INR',
          sourceId: source,
          methodId: null,
          billed: null,
          platformId: null,
          newPlatform: { id: newId(), name: `Shop ${pick(8)}` },
          categoryIds: [category],
          split: null,
          classification: null,
          isSubscription: null,
          lines: [],
          attachments: [],
        });
      return;
    case 3:
      if (source) writer.recordCashback({ ...common, sourceId: source, purchaseId: pick(2) ? (purchase ?? null) : null });
      return;
    case 4:
      if (credit && purchase) writer.linkCashback(credit, purchase);
      return;
    case 5:
      if (link) writer.unlink(link);
      return;
    case 6:
    case 7:
      if (expense)
        writer.editExpense({
          expenseId: expense,
          title: `Renamed ${pick(1000)}`,
          date: '2026-10-05',
          platformId: null,
          newPlatform: null,
          categoryIds: [category],
          classification: null,
          isSubscription: pick(2) === 1,
          description: null,
          status: 'ACTIVE',
        });
      return;
    case 8:
      if (purchase)
        writer.splitCategories(
          purchase,
          (() => {
            const amount =
              sql.one<{ m: number }>('SELECT amount_minor AS m FROM financial_transaction WHERE id = ?', purchase)?.m ?? 0;
            const part = 1 + pick(amount - 1);
            return [
              [CATEGORY.ELECTRONICS, part],
              [CATEGORY.FOOD, amount - part],
            ];
          })(),
        );
      return;
    case 9:
      writer.saveCategory({
        id: category,
        name: `Name ${pick(1000)}`,
        type: 'EXPENSE',
        parentId: null,
        icon: null,
        description: null,
      });
      return;
    case 10:
      if (purchase)
        writer.correctPayment({ id: common.id, purchaseId: purchase, corrected: common.amount, reason: 'Test', at: posting.at });
      return;
    default:
      writer.saveSetting('reporting_currency', ['INR', 'USD', 'EUR'][pick(3)] ?? 'INR');
  }
}

it.each([1, 2, 3, 4, 5, 6])(
  'any mix of edits and syncs ends the same everywhere (seed %i)',
  async (seed) => {
    const pick = random(seed);
    const phones = [
      await new Phone(server).connect('A'),
      await new Phone(server).connect('B'),
      await new Phone(server).connect('C'),
    ];
    phones[0]?.account('Bank', 'BANK_ACCOUNT');
    phones[1]?.account('Card', 'CREDIT_CARD');
    const places = [...phones, server.context];
    let edits = 0;
    for (let round = 0; round < 400; round++) {
      const place = places[pick(places.length)] ?? server.context;
      if (place instanceof Phone && pick(6) === 0) {
        const lost = pick(4) === 0;
        const during = pick(3) === 0;
        const whileSyncing = (): void => {
          for (let i = 0; during && i < 4; i++)
            try {
              step(place.sql, place.writer, pick);
            } catch (error) {
              if (!(error instanceof LedgerError)) throw error;
            }
        };
        await place.sync({ chunk: 1 + pick(9), loseAnswers: lost, whileSyncing }).catch((error: unknown) => {
          if (!lost || !(error instanceof Error) || error.message !== 'Connection lost') throw error;
        });
        continue;
      }
      try {
        step(place.sql, place.writer, pick);
        edits++;
        if (edits % 5 === 0) expectWhole(server.context.engine().data, server.context.sql);
      } catch (error) {
        if (!(error instanceof LedgerError)) throw error; // A rule refused it, as it would for a person.
      }
    }
    for (let round = 0; round < 3; round++) for (const phone of phones) await phone.sync();

    expect(edits).toBeGreaterThan(200);
    const expected = dump(server.context.sql);
    const engine = server.context.engine();
    for (const phone of phones) {
      expect(phone.dump() === expected, 'the phone and the server hold the same ledger').toBe(true);
      expect(phone.sql.all('PRAGMA foreign_key_check')).toEqual([]);
      const range = { from: '2026-10-01', to: '2026-10-31' };
      expect(new Engine(new Snapshot(phone.sql)).total(range)).toEqual(engine.total(range));
      expect((await phone.sync()).changes).toEqual([]); // Nothing keeps bouncing between devices.
    }
  },
  40_000,
);
