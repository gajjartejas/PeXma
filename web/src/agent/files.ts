import { Sql } from '../db/sql.js';
import { newId } from '../ledger/core.js';
import { type LocalDate, now } from '../time.js';

export const FILE_KIND = {
  bank_statement: 'Bank statement',
  card_statement: 'Card statement',
  payment_app: 'Payment app',
  order: 'Orders',
  email: 'E-mail',
  other: 'Other',
} as const;
export type FileKind = keyof typeof FILE_KIND;
export const FILE_STATUS = {
  new: 'Not imported',
  partial: 'Needs attention',
  done: 'Imported',
  skipped: 'Skipped',
  failed: 'Failed',
} as const;
export type FileStatus = keyof typeof FILE_STATUS;
export const isStatement = (kind: string | null): boolean => kind === 'bank_statement' || kind === 'card_statement';

export interface FileRow {
  readonly id: string;
  /** Of its content, so that a file is known again under another name. */
  readonly sha256: string;
  readonly name: string;
  readonly size: number;
  readonly kind: FileKind | null;
  readonly account_id: string | null;
  readonly period_from: LocalDate | null;
  readonly period_to: LocalDate | null;
  readonly opening: number | null;
  readonly closing: number | null;
  readonly status: FileStatus;
  readonly note: string | null;
  readonly document_id: string | null;
  readonly agent: string | null;
  readonly added_at: string;
  readonly updated_at: string;
}
/** One line of a file that a payment in the ledger stands for. Several files can tell of the same payment. */
export interface Evidence {
  readonly file_id: string;
  readonly row_key: string;
  readonly event_id: string;
  readonly account_id: string | null;
  readonly direction: 'DEBIT' | 'CREDIT';
  readonly amount: number;
  readonly date: LocalDate;
  /** What it does to the balance on the statement. */
  readonly effect: number;
  /** 1 when the payment was entered for this line, 0 when it was there already. */
  readonly created: number;
  /** The line as the agent sent it. */
  readonly row: string;
}
export type EvidenceOfFile = Evidence & Pick<FileRow, 'kind' | 'period_from' | 'period_to'>;
/** A line that waits for a decision or for another file. */
export interface OpenRow {
  readonly file_id: string;
  readonly row_key: string;
  readonly account_id: string | null;
  readonly direction: 'DEBIT' | 'CREDIT' | null;
  readonly amount: number | null;
  readonly date: LocalDate;
  readonly effect: number;
  readonly type: string;
  readonly reason: string;
  readonly row: string;
}
export interface Named {
  readonly title: string;
  readonly rank: number;
}
type Known = Partial<Omit<FileRow, 'id' | 'sha256' | 'added_at' | 'updated_at'>>;

/**
 * Which files were read, and which line of which file each payment comes from. It lets an import stop at any point, go on
 * later, take files in any order and be undone file by file. Kept beside the ledger and not synced: the phone needs none
 * of it.
 */
export class ImportFiles {
  readonly sql: Sql;

  constructor(file: string) {
    this.sql = new Sql(file);
    this.sql.db.exec(`
      CREATE TABLE IF NOT EXISTS file (
        id TEXT PRIMARY KEY NOT NULL, sha256 TEXT NOT NULL UNIQUE, name TEXT NOT NULL, size INTEGER NOT NULL, kind TEXT, account_id TEXT,
        period_from TEXT, period_to TEXT, opening INTEGER, closing INTEGER,
        status TEXT NOT NULL CHECK (status IN ('new', 'partial', 'done', 'skipped', 'failed')), note TEXT, document_id TEXT, agent TEXT,
        added_at TEXT NOT NULL, updated_at TEXT NOT NULL
      );
      CREATE INDEX IF NOT EXISTS file_by_account ON file(account_id, period_from);
      CREATE TABLE IF NOT EXISTS evidence (
        file_id TEXT NOT NULL REFERENCES file(id), row_key TEXT NOT NULL, event_id TEXT NOT NULL, account_id TEXT, direction TEXT NOT NULL,
        amount INTEGER NOT NULL, date TEXT NOT NULL, effect INTEGER NOT NULL, created INTEGER NOT NULL, row TEXT NOT NULL, PRIMARY KEY (file_id, row_key)
      ) WITHOUT ROWID;
      CREATE INDEX IF NOT EXISTS evidence_by_event ON evidence(event_id);
      CREATE INDEX IF NOT EXISTS evidence_by_account ON evidence(account_id, date);
      CREATE TABLE IF NOT EXISTS open_row (
        file_id TEXT NOT NULL REFERENCES file(id), row_key TEXT NOT NULL, account_id TEXT, direction TEXT, amount INTEGER, date TEXT NOT NULL,
        effect INTEGER NOT NULL, type TEXT NOT NULL, reason TEXT NOT NULL, row TEXT NOT NULL, PRIMARY KEY (file_id, row_key)
      ) WITHOUT ROWID;
      CREATE INDEX IF NOT EXISTS open_by_amount ON open_row(amount, date);
      CREATE TABLE IF NOT EXISTS reference (value TEXT NOT NULL, event_id TEXT NOT NULL, PRIMARY KEY (value, event_id)) WITHOUT ROWID;
      CREATE INDEX IF NOT EXISTS reference_by_event ON reference(event_id);
      CREATE TABLE IF NOT EXISTS named (event_id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, rank INTEGER NOT NULL) WITHOUT ROWID;
      CREATE TABLE IF NOT EXISTS alias (word TEXT PRIMARY KEY NOT NULL, platform_id TEXT NOT NULL) WITHOUT ROWID;
    `);
  }

  // Files ------------------------------------------------------------------------------------------------------------------

  file(id: string): FileRow | undefined {
    return this.sql.one('SELECT * FROM file WHERE id = ?', id);
  }
  bySha(sha256: string): FileRow | undefined {
    return this.sql.one('SELECT * FROM file WHERE sha256 = ?', sha256);
  }

  /** Remembers a file, or updates what is known about it. */
  remember(sha256: string, known: Known): FileRow {
    return this.sql.write(() => {
      const at = now();
      const existing = this.bySha(sha256);
      if (existing) {
        const patch = Object.fromEntries(Object.entries(known).filter(([, value]) => value !== undefined && value !== null));
        if (Object.keys(patch).length > 0) this.sql.update('file', existing.id, { ...patch, updated_at: at });
        return this.bySha(sha256) ?? existing;
      }
      const row: FileRow = {
        id: newId(),
        sha256,
        name: known.name ?? 'File',
        size: known.size ?? 0,
        kind: known.kind ?? null,
        account_id: known.account_id ?? null,
        period_from: known.period_from ?? null,
        period_to: known.period_to ?? null,
        opening: known.opening ?? null,
        closing: known.closing ?? null,
        status: known.status ?? 'new',
        note: known.note ?? null,
        document_id: known.document_id ?? null,
        agent: known.agent ?? null,
        added_at: at,
        updated_at: at,
      };
      this.sql.insert('file', row);
      return row;
    });
  }

  setStatus(id: string, status: FileStatus, note: string | null): void {
    this.sql.update('file', id, { status, note, updated_at: now() });
  }

  files(
    filter: { readonly status?: FileStatus | undefined; readonly accountId?: string | undefined },
    limit: number,
    offset = 0,
  ): FileRow[] {
    return this.sql.all(
      `SELECT * FROM file WHERE (? IS NULL OR status = ?) AND (? IS NULL OR account_id = ?) ORDER BY updated_at DESC, name LIMIT ? OFFSET ?`,
      filter.status ?? null,
      filter.status ?? null,
      filter.accountId ?? null,
      filter.accountId ?? null,
      limit,
      offset,
    );
  }

  counts(): { readonly status: FileStatus; readonly kind: FileKind | null; readonly files: number }[] {
    return this.sql.all('SELECT status, kind, count(*) AS files FROM file GROUP BY status, kind ORDER BY status, kind');
  }

  statements(accountId: string): FileRow[] {
    return this.sql.all(
      `SELECT * FROM file WHERE account_id = ? AND kind IN ('bank_statement', 'card_statement') AND period_from IS NOT NULL
         AND period_to IS NOT NULL AND status IN ('partial', 'done') ORDER BY period_from, period_to`,
      accountId,
    );
  }

  // Lines ------------------------------------------------------------------------------------------------------------------

  evidenceFor(fileId: string, key: string): Evidence | undefined {
    return this.sql.one('SELECT * FROM evidence WHERE file_id = ? AND row_key = ?', fileId, key);
  }
  evidenceOf(eventId: string): EvidenceOfFile[] {
    return this.sql.all(
      'SELECT e.*, f.kind, f.period_from, f.period_to FROM evidence e JOIN file f ON f.id = e.file_id WHERE e.event_id = ?',
      eventId,
    );
  }
  /** The day on which an account's own statement has a payment. */
  statementDate(eventId: string, accountId: string): LocalDate | null {
    return (
      this.sql.one<{ date: LocalDate | null }>(
        `SELECT min(e.date) AS date FROM evidence e JOIN file f ON f.id = e.file_id
         WHERE e.event_id = ? AND e.account_id = ? AND f.kind IN ('bank_statement', 'card_statement')`,
        eventId,
        accountId,
      )?.date ?? null
    );
  }
  evidenceIn(fileId: string): Evidence[] {
    return this.sql.all('SELECT * FROM evidence WHERE file_id = ?', fileId);
  }
  addEvidence(evidence: Evidence): void {
    this.sql.write(() => {
      this.sql.insert('evidence', evidence, 'OR REPLACE');
      this.sql.run('DELETE FROM open_row WHERE file_id = ? AND row_key = ?', evidence.file_id, evidence.row_key);
    });
  }
  /** Takes a line off a payment that turned out to belong to another line. */
  release(evidence: Evidence, references: readonly string[]): void {
    this.sql.write(() => {
      this.sql.run('DELETE FROM evidence WHERE file_id = ? AND row_key = ?', evidence.file_id, evidence.row_key);
      for (const value of references)
        this.sql.run('DELETE FROM reference WHERE value = ? AND event_id = ?', value, evidence.event_id);
      this.sql.run('UPDATE named SET rank = 0 WHERE event_id = ?', evidence.event_id);
    });
  }
  /** Sums of a file's lines: what they do to the balance, and how many there are. */
  sums(fileId: string): { readonly effect: number; readonly lines: number; readonly open: number } {
    const sum = (table: string) =>
      this.sql.one<{ effect: number; lines: number }>(
        `SELECT coalesce(sum(effect), 0) AS effect, count(*) AS lines FROM ${table} WHERE file_id = ?`,
        fileId,
      ) ?? { effect: 0, lines: 0 };
    const [done, open] = [sum('evidence'), sum('open_row')];
    return { effect: done.effect + open.effect, lines: done.lines + open.lines, open: open.lines };
  }

  keepOpen(row: OpenRow): void {
    this.sql.insert('open_row', row, 'OR REPLACE');
  }
  openRow(fileId: string, key: string): OpenRow | undefined {
    return this.sql.one('SELECT * FROM open_row WHERE file_id = ? AND row_key = ?', fileId, key);
  }
  openRows(fileId: string | null, limit: number, offset = 0): OpenRow[] {
    return this.sql.all(
      'SELECT * FROM open_row WHERE (? IS NULL OR file_id = ?) ORDER BY date, file_id, row_key LIMIT ? OFFSET ?',
      fileId,
      fileId,
      limit,
      offset,
    );
  }
  openCount(): number {
    return this.sql.one<{ n: number }>('SELECT count(*) AS n FROM open_row')?.n ?? 0;
  }
  /** The other half of a transfer that also waits. */
  openHalves(accountId: string, direction: 'DEBIT' | 'CREDIT', amount: number, from: LocalDate, to: LocalDate): OpenRow[] {
    return this.sql.all(
      `SELECT * FROM open_row WHERE amount = ? AND date BETWEEN ? AND ? AND direction = ? AND account_id <> ?
         AND type IN ('transfer', 'card_payment') ORDER BY date`,
      amount,
      from,
      to,
      direction,
      accountId,
    );
  }
  dropOpen(fileId: string, key: string): void {
    this.sql.run('DELETE FROM open_row WHERE file_id = ? AND row_key = ?', fileId, key);
  }

  /** Everything that pointed at one event now points at the event that took its place. */
  move(fromId: string, toId: string): void {
    this.sql.write(() => {
      this.sql.run('UPDATE evidence SET event_id = ? WHERE event_id = ?', toId, fromId);
      this.sql.run('INSERT OR IGNORE INTO reference SELECT value, ? FROM reference WHERE event_id = ?', toId, fromId);
      this.forget(fromId);
    });
  }
  private forget(eventId: string): void {
    this.sql.run('DELETE FROM reference WHERE event_id = ?', eventId);
    this.sql.run('DELETE FROM named WHERE event_id = ?', eventId);
  }

  /** Forgets the lines of a file. The events it was the only source of must be cancelled first. */
  clear(fileId: string, cancelled: readonly string[]): void {
    this.sql.write(() => {
      // What this file entered and another one also shows now belongs to the other one.
      this.sql.run(
        `UPDATE evidence SET created = 1 WHERE file_id <> ? AND event_id IN (SELECT event_id FROM evidence WHERE file_id = ? AND created = 1)`,
        fileId,
        fileId,
      );
      this.sql.run('DELETE FROM evidence WHERE file_id = ?', fileId);
      this.sql.run('DELETE FROM open_row WHERE file_id = ?', fileId);
      for (const id of cancelled) this.forget(id);
      this.setStatus(fileId, 'new', 'Undone');
    });
  }

  // What identifies a payment ------------------------------------------------------------------------------------------------

  references(eventId: string): string[] {
    return this.sql.all<{ value: string }>('SELECT value FROM reference WHERE event_id = ?', eventId).map((row) => row.value);
  }
  withReference(value: string): string[] {
    return this.sql.all<{ id: string }>('SELECT event_id AS id FROM reference WHERE value = ?', value).map((row) => row.id);
  }
  addReferences(eventId: string, values: readonly string[]): void {
    for (const value of values) this.sql.insert('reference', { value, event_id: eventId }, 'OR IGNORE');
  }

  /** The name that an import gave a payment last. When it reads differently now, the owner changed it, and it stays. */
  named(eventId: string): Named | undefined {
    return this.sql.one('SELECT title, rank FROM named WHERE event_id = ?', eventId);
  }
  setNamed(eventId: string, named: Named): void {
    this.sql.insert('named', { event_id: eventId, ...named }, 'OR REPLACE');
  }

  /** Other words for a merchant on statements, such as "grofers" for Blinkit. */
  aliases(): { readonly word: string; readonly platform_id: string }[] {
    return this.sql.all('SELECT word, platform_id FROM alias');
  }
  addAlias(word: string, platformId: string): void {
    this.sql.insert('alias', { word, platform_id: platformId }, 'OR REPLACE');
  }

  close(): void {
    this.sql.close();
  }
}
