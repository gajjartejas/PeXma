import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type * as M from '../src/db/model.js';
import { migrate, Sql } from '../src/db/sql.js';
import { ensureDefaults } from '../src/ledger/seed.js';
import { LedgerWriter, newId } from '../src/ledger/writer.js';
import { Engine } from '../src/reporting/engine.js';
import { Snapshot } from '../src/reporting/snapshot.js';
import { now } from '../src/time.js';

export const MIGRATIONS = join(import.meta.dirname, '../../database');

/** A real SQLite ledger in a temporary file, migrated with the shared scripts. */
export class Fixture {
  readonly directory = mkdtempSync(join(tmpdir(), 'ledger-'));
  readonly sql = new Sql(join(this.directory, 'ledger.db'));
  readonly writer = new LedgerWriter(this.sql);

  constructor(zone = 'Asia/Kolkata') {
    migrate(this.sql, MIGRATIONS);
    ensureDefaults(this.sql, now(), zone);
  }

  engine(): Engine {
    return new Engine(new Snapshot(this.sql));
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
