import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import Database from 'better-sqlite3';

export type Value = string | number | null;

/** A small typed layer over better-sqlite3 that keeps prepared statements. Table and column names never come from input. */
export class Sql {
  readonly db: Database.Database;
  private readonly statements = new Map<string, Database.Statement<Value[]>>();

  constructor(file: string) {
    this.db = new Database(file);
    this.db.pragma('journal_mode = WAL');
    this.db.pragma('synchronous = NORMAL');
    this.db.pragma('busy_timeout = 5000');
    this.db.pragma('foreign_keys = ON');
  }

  private prepare(sql: string): Database.Statement<Value[]> {
    let statement = this.statements.get(sql);
    if (!statement) {
      statement = this.db.prepare<Value[]>(sql);
      this.statements.set(sql, statement);
    }
    return statement;
  }

  one<T>(sql: string, ...values: Value[]): T | undefined {
    return this.prepare(sql).get(...values) as T | undefined;
  }

  all<T>(sql: string, ...values: Value[]): T[] {
    return this.prepare(sql).all(...values) as T[];
  }

  /** Rows one at a time, as lists of columns. Nothing else may run on the database until the last one. */
  *each<T extends Value[]>(sql: string, ...values: Value[]): Generator<T> {
    yield* this.db
      .prepare<Value[]>(sql)
      .raw(true)
      .iterate(...values) as IterableIterator<T>;
  }

  run(sql: string, ...values: Value[]): number {
    return this.prepare(sql).run(...values).changes;
  }

  insert(table: string, row: object, conflict: '' | 'OR IGNORE' | 'OR REPLACE' = ''): void {
    const entries = Object.entries(row) as [string, Value][];
    const columns = entries.map(([column]) => column).join(', ');
    this.run(
      `INSERT ${conflict} INTO ${table}(${columns}) VALUES (${entries.map(() => '?').join(', ')})`,
      ...entries.map(([, v]) => v),
    );
  }

  update(table: string, id: string, patch: object): void {
    const entries = Object.entries(patch) as [string, Value][];
    this.run(
      `UPDATE ${table} SET ${entries.map(([column]) => `${column} = ?`).join(', ')} WHERE id = ?`,
      ...entries.map(([, v]) => v),
      id,
    );
  }

  /** Takes the write lock first, so checks inside see the state they are about to change. Nested calls join in. */
  write<T>(action: () => T): T {
    return this.db.inTransaction ? action() : this.db.transaction(action).immediate();
  }

  close(): void {
    this.db.close();
  }
}

/** Applies the numbered scripts after the database's version. Each script commits itself or leaves nothing behind. */
export function migrate(sql: Sql, directory: string): number {
  const scripts = readdirSync(directory)
    .filter((name) => /^\d{3}_.*\.sql$/.test(name))
    .sort();
  let version = sql.db.pragma('user_version', { simple: true }) as number;
  if (version > scripts.length)
    throw new Error(`The database is version ${version}, newer than this server supports (${scripts.length})`);
  for (const name of scripts.slice(version)) {
    try {
      sql.db.exec(readFileSync(join(directory, name), 'utf8'));
    } catch (error) {
      if (sql.db.inTransaction) sql.db.exec('ROLLBACK');
      throw new Error(`Migration ${name} failed`, { cause: error });
    }
    version = sql.db.pragma('user_version', { simple: true }) as number;
  }
  return version;
}
