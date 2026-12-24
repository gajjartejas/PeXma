import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { expect } from 'vitest';
import type * as M from '../src/db/model.js';
import { migrate, Sql } from '../src/db/sql.js';
import { ensureDefaults } from '../src/ledger/seed.js';
import { LedgerWriter, newId } from '../src/ledger/writer.js';
import { Engine } from '../src/reporting/engine.js';
import { Snapshot, SnapshotCache } from '../src/reporting/snapshot.js';
import { now } from '../src/time.js';

export const MIGRATIONS = join(import.meta.dirname, '../../database');

/** Checks that a ledger kept up to date by reading what changed equals one read in full. */
export function expectWhole(kept: Snapshot, sql: Sql): void {
  const parts = (from: Snapshot) => ({
    events: from.events,
    event: from.event,
    expense: from.expense,
    linksFrom: from.linksFrom,
    linksTo: from.linksTo,
    eventsByExpense: from.eventsByExpense,
    few: [from.sources, from.methods, from.categories, from.platforms, from.items, from.budgets, from.recurring, from.snapshots],
    rest: [from.attachments, from.currency, from.zone],
  });
  expect(parts(kept)).toEqual(parts(new Snapshot(sql)));
  const balances = sql.all<{ id: string; balance: number }>(
    'SELECT payment_source_id AS id, CAST(balance_minor AS INTEGER) AS balance FROM account_balance ORDER BY id',
  );
  expect(balances).toEqual(kept.sources.map(({ id, balance }) => ({ id, balance })).sort((a, b) => (a.id < b.id ? -1 : 1)));
}

/** A real SQLite ledger in a temporary file, migrated with the shared scripts. */
export class Fixture {
  readonly directory = mkdtempSync(join(tmpdir(), 'ledger-'));
  readonly sql = new Sql(join(this.directory, 'ledger.db'));
  readonly writer = new LedgerWriter(this.sql);

  constructor(zone = 'Asia/Kolkata') {
    migrate(this.sql, MIGRATIONS);
    ensureDefaults(this.sql, now(), zone);
  }

  private readonly cache = new SnapshotCache(this.sql);

  /** Reports on the ledger as the server keeps it. Every test also checks that copy. */
  engine(): Engine {
    const kept = this.cache.get();
    expectWhole(kept, this.sql);
    return new Engine(kept);
  }

  account(name: string, type: M.SourceType, currency = 'INR', opening = 0): string {
    return this.writer.saveSource({
      id: newId(),
      name,
      type,
      currency,
      openingBalance: opening,
      institution: null,
      lastFour: type === 'CREDIT_CARD' ? '1234' : null,
      creditLimit: null,
      billDay: null,
      dueDay: null,
      description: null,
      status: 'ACTIVE',
    });
  }
}
