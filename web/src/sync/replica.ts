import type { ChangeRow } from '../db/model.js';
import type { Sql, Value } from '../db/sql.js';
import { OLDEST } from '../ledger/seed.js';
import type { Instant } from '../time.js';
import { EXAMPLE_IDS } from './example.js';

type Row = Readonly<Record<string, Value>>;

/** A whole record: its root row and the rows that belong to it. */
export interface RecordData {
  readonly row: Row;
  readonly parts: Readonly<Record<string, readonly Row[]>>;
}
export interface Change {
  readonly kind: Kind;
  readonly id: string;
  readonly changedAt: Instant;
  /** Null when the record was deleted. */
  readonly data: RecordData | null;
}

interface Shape {
  readonly table: string;
  readonly key: string;
  /** Tables whose rows travel with the record, and the column that points back to it. */
  readonly parts: Readonly<Record<string, string>>;
}

/** Every kind of record, ordered so that each one comes after those it refers to. Matches 003_sync.sql. */
export const KINDS = {
  setting: { table: 'app_setting', key: 'key', parts: {} },
  attachment: { table: 'attachment', key: 'id', parts: {} },
  payment_source: { table: 'payment_source', key: 'id', parts: { payment_source_attachment: 'payment_source_id' } },
  payment_method: { table: 'payment_method', key: 'id', parts: {} },
  category: { table: 'category', key: 'id', parts: {} },
  platform: { table: 'platform', key: 'id', parts: {} },
  item: { table: 'item', key: 'id', parts: { item_category: 'item_id', item_attachment: 'item_id' } },
  expense: {
    table: 'expense',
    key: 'id',
    parts: { expense_item: 'expense_id', expense_category: 'expense_id', expense_attachment: 'expense_id' },
  },
  transaction: {
    table: 'financial_transaction',
    key: 'id',
    parts: {
      account_entry: 'transaction_id',
      account_conversion: 'transaction_id',
      budget_valuation: 'transaction_id',
      transaction_category: 'transaction_id',
      category_allocation: 'transaction_id',
      financial_transaction_attachment: 'financial_transaction_id',
    },
  },
  relationship: { table: 'transaction_relationship', key: 'id', parts: {} },
  budget: { table: 'budget', key: 'id', parts: {} },
  recurring: { table: 'recurring_expense', key: 'id', parts: {} },
  snapshot: { table: 'balance_snapshot', key: 'id', parts: {} },
  audit: { table: 'audit_log', key: 'id', parts: {} },
} as const satisfies Readonly<Record<string, Shape>>;
export type Kind = keyof typeof KINDS;
export const isKind = (text: string): text is Kind => Object.hasOwn(KINDS, text);

/** A change that cannot be stored, such as one with an unknown column. */
export class BadChange extends Error {}

/**
 * Reads and writes whole records with their change times. The newest change to a record replaces the older one,
 * parts included, so a record is always one side's complete version and never a mixture.
 */
export class Replica {
  private readonly columns = new Map<string, ReadonlySet<string>>();
  /** Columns that refer to each table, read from the schema once. */
  private references: readonly { readonly to: string; readonly table: string; readonly column: string }[] | undefined;

  constructor(private readonly sql: Sql) {}

  // Reading --------------------------------------------------------------------------------------------------------------

  journal(kind: Kind, id: string): ChangeRow | undefined {
    return this.sql.one('SELECT * FROM sync_change WHERE kind = ? AND record_id = ?', kind, id);
  }

  /** The number of the latest change recorded here, including replaced ones. */
  latest(): number {
    return this.sql.one<{ seq: number }>("SELECT seq FROM sqlite_sequence WHERE name = 'sync_change'")?.seq ?? 0;
  }

  /** Changes after a point, except those that came from one device. */
  since(seq: number, exceptOrigin: string, limit: number): ChangeRow[] {
    return this.sql.all(
      'SELECT * FROM sync_change WHERE seq > ? AND (origin IS NULL OR origin <> ?) ORDER BY seq LIMIT ?',
      seq,
      exceptOrigin,
      limit,
    );
  }

  /**
   * Changes to one kind of record, for a device that is far behind. Asking for the kinds in the order of {@link KINDS}
   * brings every record after those it refers to, so the device can store each part as it comes.
   */
  sinceOfKind(kind: Kind, deleted: boolean, after: number, exceptOrigin: string, limit: number): ChangeRow[] {
    // The plus sign keeps SQLite on the order of changes instead of sorting every change of this kind each time.
    return this.sql.all(
      'SELECT * FROM sync_change WHERE seq > ? AND +kind = ? AND deleted = ? AND (origin IS NULL OR origin <> ?) ORDER BY seq LIMIT ?',
      after,
      kind,
      deleted ? 1 : 0,
      exceptOrigin,
      limit,
    );
  }

  read(change: ChangeRow): Change {
    if (!isKind(change.kind)) throw new BadChange(`Unknown kind ${change.kind}`);
    const shape: Shape = KINDS[change.kind];
    const row =
      change.deleted === 1
        ? undefined
        : this.sql.one<Row>(`SELECT * FROM ${shape.table} WHERE ${shape.key} = ?`, change.record_id);
    const parts =
      row &&
      Object.fromEntries(
        Object.entries(shape.parts).map(([table, column]) => [
          table,
          this.sql.all<Row>(`SELECT * FROM ${table} WHERE ${column} = ? ORDER BY rowid`, change.record_id),
        ]),
      );
    return { kind: change.kind, id: change.record_id, changedAt: change.changed_at, data: row && parts ? { row, parts } : null };
  }

  /** True when the record here is exactly this one, as after a sync whose answer was lost. */
  holds(change: Change, here: Change): boolean {
    if (change.data === null || here.data === null) return change.data === here.data;
    const same = (a: Row, b: Row): boolean => Object.keys(b).every((name) => (a[name] ?? null) === b[name]);
    if (!same(change.data.row, here.data.row)) return false;
    return Object.entries(here.data.parts).every(([table, rows]) => {
      const sent = change.data?.parts[table] ?? [];
      return sent.length === rows.length && rows.every((row, index) => same(sent[index] ?? {}, row));
    });
  }

  // Writing --------------------------------------------------------------------------------------------------------------

  /** Runs changes from another device as one transaction, without reporting them as changes made here. */
  receive<T>(action: () => T): T {
    return this.sql.write(() => {
      this.sql.db.pragma('defer_foreign_keys = ON'); // Records may arrive before those they refer to.
      this.sql.run("UPDATE sync_state SET value = '1' WHERE key = 'applying'");
      const result = action();
      this.sql.run("UPDATE sync_state SET value = '0' WHERE key = 'applying'");
      return result;
    });
  }

  /**
   * Stores a change if it is newer than what is here. Returns whether it was stored. Call within receive.
   *
   * Only the server decides this way. Devices send their changes first, then take whatever the server has.
   */
  apply(change: Change, origin: string): boolean {
    const known = this.journal(change.kind, change.id);
    if (known && known.changed_at >= change.changedAt) return false;
    // A record that something here still uses stays, and goes back to the device that deleted it.
    if (change.data === null && this.isReferenced(change.kind, change.id)) return false;
    if (change.data !== null && !this.makeRoom(change)) {
      this.record(change.kind, change.id, change.changedAt, true, null);
      return false;
    }
    this.store(change, origin);
    return true;
  }

  /** Replaces a record with this version, whatever was here. Call within receive. */
  store(change: Change, origin: string): void {
    const shape: Shape = KINDS[change.kind];
    if (change.data === null) {
      if (!this.mayDelete(change)) throw new BadChange(`A ${change.kind} cannot be deleted`);
      for (const [table, column] of Object.entries(shape.parts))
        this.sql.run(`DELETE FROM ${table} WHERE ${column} = ?`, change.id);
      this.sql.run(`DELETE FROM ${shape.table} WHERE ${shape.key} = ?`, change.id);
    } else {
      if (change.data.row[shape.key] !== change.id) throw new BadChange('The record does not match its ID');
      this.upsert(shape, change.data.row);
      for (const [table, column] of Object.entries(shape.parts)) {
        this.sql.run(`DELETE FROM ${table} WHERE ${column} = ?`, change.id);
        for (const part of change.data.parts[table] ?? []) {
          if (part[column] !== change.id) throw new BadChange('A part does not belong to its record');
          this.sql.insert(table, this.checked(table, part));
        }
      }
    }
    this.record(change.kind, change.id, change.changedAt, change.data === null, origin);
  }

  /** Real records are archived, never deleted. Only links, observed balances and the example ledger can go. */
  private mayDelete({ kind, id }: Change): boolean {
    if (kind === 'relationship' || kind === 'snapshot' || EXAMPLE_IDS.has(id)) return true;
    const entry =
      kind === 'audit' ? this.sql.one<{ entity: string }>('SELECT entity_id AS entity FROM audit_log WHERE id = ?', id) : null;
    return entry === undefined || (entry !== null && EXAMPLE_IDS.has(entry.entity));
  }

  /** True when a record other than itself still points to this one. */
  isReferenced(kind: Kind, id: string): boolean {
    const shape: Shape = KINDS[kind];
    this.references ??= this.sql
      .all<{ name: string }>("SELECT name FROM sqlite_master WHERE type = 'table'")
      .flatMap(({ name }) =>
        this.sql
          .all<{ table: string; from: string }>(`SELECT "table", "from" FROM pragma_foreign_key_list('${name}')`)
          .map((key) => ({ to: key.table, table: name, column: key.from })),
      );
    return this.references.some(
      ({ to, table, column }) =>
        to === shape.table &&
        shape.parts[table] !== column &&
        this.sql.one(`SELECT 1 FROM ${table} WHERE ${column} = ?`, id) !== undefined,
    );
  }

  private record(kind: Kind, id: string, at: Instant, deleted: boolean, origin: string | null): void {
    this.sql.run('DELETE FROM sync_change WHERE kind = ? AND record_id = ?', kind, id);
    this.sql.insert('sync_change', { kind, record_id: id, changed_at: at, deleted: deleted ? 1 : 0, origin });
  }

  /**
   * Two devices can each create a record where only one may exist: the same cashback linked to two purchases, or two
   * snapshots at one moment. The newest stays. Returns false when that is not the incoming one.
   */
  private makeRoom(change: Change): boolean {
    const rivals = this.rivals(change);
    for (const { id } of rivals) if ((this.journal(change.kind, id)?.changed_at ?? OLDEST) > change.changedAt) return false;
    for (const { id } of rivals) {
      this.sql.run(`DELETE FROM ${KINDS[change.kind].table} WHERE id = ?`, id);
      this.record(change.kind, id, change.changedAt, true, null);
    }
    return true;
  }

  /** Records here that cannot exist beside an incoming one. */
  rivals(change: Change): { readonly id: string }[] {
    const row = change.data?.row ?? {};
    const value = (column: string): Value => row[column] ?? null;
    if (change.kind === 'relationship') {
      return this.sql.all(
        `SELECT id FROM transaction_relationship WHERE id <> ? AND source_transaction_id = ? AND type = ?
         AND (target_transaction_id = ? OR type IN ('CASHBACK_FOR', 'REVERSAL_OF'))`,
        change.id,
        value('source_transaction_id'),
        value('type'),
        value('target_transaction_id'),
      );
    }
    if (change.kind === 'snapshot') {
      return this.sql.all(
        'SELECT id FROM balance_snapshot WHERE id <> ? AND payment_source_id = ? AND snapshot_date = ?',
        change.id,
        value('payment_source_id'),
        value('snapshot_date'),
      );
    }
    return [];
  }

  private upsert(shape: Shape, row: Row): void {
    const values = this.checked(shape.table, row);
    const names = Object.keys(values);
    this.sql.run(
      `INSERT INTO ${shape.table}(${names.join(', ')}) VALUES (${names.map(() => '?').join(', ')})
       ON CONFLICT(${shape.key}) DO UPDATE SET ${names.map((name) => `${name} = excluded.${name}`).join(', ')}`,
      ...Object.values(values),
    );
  }

  /** Column names end up in SQL, so only names that exist in the table are let through. */
  private checked(table: string, row: Row): Row {
    let known = this.columns.get(table);
    if (!known) {
      known = new Set(
        this.sql.all<{ name: string }>(`SELECT name FROM pragma_table_info('${table}')`).map((column) => column.name),
      );
      this.columns.set(table, known);
    }
    for (const name of Object.keys(row)) if (!known.has(name)) throw new BadChange(`Unknown field ${name}`);
    return row;
  }
}
