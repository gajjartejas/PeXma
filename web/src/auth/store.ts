import { createHash, randomBytes, scrypt as scryptCallback, timingSafeEqual } from 'node:crypto';
import { promisify } from 'node:util';
import { AgentAccess } from '../agent/access.js';
import { Sql } from '../db/sql.js';
import { newId } from '../ledger/core.js';
import { now } from '../time.js';

const scrypt = promisify<string, Buffer, number, { N: number; r: number; p: number; maxmem: number }, Buffer>(scryptCallback);
const COST = { N: 2 ** 16, r: 8, p: 1, maxmem: 96 * 1024 * 1024 };
export const MIN_PASSWORD = 10;
export const SESSION_DAYS = 30;

const digest = (secret: string): string => createHash('sha256').update(secret).digest('hex');
const equal = (a: string, b: string): boolean => a.length === b.length && timingSafeEqual(Buffer.from(a), Buffer.from(b));

export interface Session {
  readonly id: string;
  readonly csrf: string;
}
export interface Device {
  readonly id: string;
  readonly name: string;
  readonly created_at: string;
  readonly last_sync_at: string | null;
}

/**
 * The login, sessions, signed-in phones and AI agents. Kept in its own database, so none of it is ever synced or included in a
 * backup download. Only hashes are stored: a copy of the file does not let anyone in.
 */
export class AuthStore {
  private readonly sql: Sql;
  /** AI agents that may use the ledger. */
  readonly agents: AgentAccess;
  /** Shown once in the server log, to prove that whoever sets the first password runs the server. */
  readonly setupCode: string | null;
  private checks: Promise<unknown> = Promise.resolve();
  private waiting = 0;

  constructor(file: string) {
    this.sql = new Sql(file);
    this.sql.db.exec(`
      CREATE TABLE IF NOT EXISTS login (id INTEGER PRIMARY KEY CHECK (id = 1), salt TEXT NOT NULL, hash TEXT NOT NULL, updated_at TEXT NOT NULL);
      CREATE TABLE IF NOT EXISTS session (id TEXT PRIMARY KEY NOT NULL, csrf TEXT NOT NULL, expires_at TEXT NOT NULL);
      CREATE TABLE IF NOT EXISTS device (
        id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, token TEXT NOT NULL UNIQUE, created_at TEXT NOT NULL, last_sync_at TEXT
      );
    `);
    this.agents = new AgentAccess(this.sql);
    this.setupCode = this.hasPassword()
      ? null
      : randomBytes(5)
          .toString('hex')
          .toUpperCase()
          .replace(/(.{5})/, '$1-');
  }

  hasPassword(): boolean {
    return this.sql.one('SELECT 1 FROM login') !== undefined;
  }

  checkSetupCode(code: string): boolean {
    return this.setupCode !== null && !this.hasPassword() && equal(digest(code.trim().toUpperCase()), digest(this.setupCode));
  }

  /** For someone who forgot the password and runs the server. A new setup code is shown at the next start. */
  forgetPassword(): void {
    this.sql.write(() => {
      this.sql.run('DELETE FROM login');
      this.sql.run('DELETE FROM session');
    });
  }

  /** Setting a password signs every browser out. Phones keep their own tokens. */
  async setPassword(password: string): Promise<void> {
    const salt = randomBytes(16);
    const hash = await scrypt(password, salt, 32, COST);
    this.sql.write(() => {
      this.sql.insert(
        'login',
        { id: 1, salt: salt.toString('hex'), hash: hash.toString('hex'), updated_at: now() },
        'OR REPLACE',
      );
      this.sql.run('DELETE FROM session');
    });
  }

  /**
   * Each check needs 64 MB, so they run one at a time: a flood of sign-in attempts cannot use up the server's memory.
   * Returns null when too many are already waiting.
   */
  async checkPassword(password: string): Promise<boolean | null> {
    if (this.waiting >= 20) return null;
    this.waiting++;
    const check = this.checks.then(() => this.compare(password));
    this.checks = check.catch(() => undefined);
    try {
      return await check;
    } finally {
      this.waiting--;
    }
  }

  private async compare(password: string): Promise<boolean> {
    const row = this.sql.one<{ salt: string; hash: string }>('SELECT salt, hash FROM login');
    // Do the same work when there is no login, so the answer takes equally long.
    const hash = await scrypt(password, Buffer.from(row?.salt ?? '00', 'hex'), 32, COST);
    return row !== undefined && equal(hash.toString('hex'), row.hash);
  }

  createSession(): { readonly token: string; readonly session: Session } {
    const token = randomBytes(32).toString('base64url');
    const session = { id: digest(token), csrf: randomBytes(24).toString('base64url') };
    this.sql.run('DELETE FROM session WHERE expires_at < ?', now());
    this.sql.insert('session', { ...session, expires_at: new Date(Date.now() + SESSION_DAYS * 86_400_000).toISOString() });
    return { token, session };
  }

  session(token: string): Session | undefined {
    return this.sql.one('SELECT id, csrf FROM session WHERE id = ? AND expires_at > ?', digest(token), now());
  }

  endSession(id: string): void {
    this.sql.run('DELETE FROM session WHERE id = ?', id);
  }

  addDevice(name: string): { readonly token: string; readonly id: string } {
    const token = randomBytes(32).toString('base64url');
    const id = newId();
    this.sql.insert('device', {
      id,
      name: name.trim().slice(0, 80) || 'Phone',
      token: digest(token),
      created_at: now(),
      last_sync_at: null,
    });
    return { token, id };
  }

  device(token: string): Device | undefined {
    return this.sql.one('SELECT id, name, created_at, last_sync_at FROM device WHERE token = ?', digest(token));
  }

  devices(): Device[] {
    return this.sql.all('SELECT id, name, created_at, last_sync_at FROM device ORDER BY created_at');
  }

  synced(id: string): void {
    this.sql.run('UPDATE device SET last_sync_at = ? WHERE id = ?', now(), id);
  }

  removeDevice(id: string): void {
    this.sql.run('DELETE FROM device WHERE id = ?', id);
  }

  close(): void {
    this.sql.close();
  }
}

export { equal as sameSecret };
