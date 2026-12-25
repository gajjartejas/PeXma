import { createHash, randomBytes, timingSafeEqual } from 'node:crypto';
import type { Sql } from '../db/sql.js';
import { newId } from '../ledger/core.js';
import { now } from '../time.js';

export const SCOPES = { read: 'ledger:read', write: 'ledger:write' } as const;
export const ALL_SCOPES = Object.values(SCOPES).join(' ');

const MINUTE = 60_000;
const DAY = 86_400_000;
const LIFE = { code: 5 * MINUTE, access: 60 * MINUTE, refresh: 180 * DAY, upload: 12 * 60 * MINUTE } as const;
/** An agent that did not get the answer to a refresh asks again with the same token. Later than this, it was copied. */
const RETRY = MINUTE;
const MOST_CLIENTS = 200;

const digest = (secret: string): string => createHash('sha256').update(secret).digest('hex');
const secret = (): string => randomBytes(32).toString('base64url');
const after = (ms: number): string => new Date(Date.now() + ms).toISOString();

export interface Client {
  readonly id: string;
  readonly name: string;
  readonly redirects: readonly string[];
}
/** An AI agent that was allowed in, until it is disconnected. */
export interface Agent {
  readonly id: string;
  readonly name: string;
  readonly scope: string;
  readonly created_at: string;
  readonly last_used_at: string | null;
}
export interface Request_ {
  readonly clientId: string;
  readonly redirect: string;
  readonly challenge: string;
  readonly scope: string;
}
export interface Tokens {
  readonly access: string;
  readonly refresh: string;
  readonly scope: string;
  readonly seconds: number;
}

/** What a program may be sent back to: a secure site, or itself on this computer. */
export function isRedirect(text: string): boolean {
  if (!URL.canParse(text)) return false;
  const url = new URL(text);
  if (url.hash !== '' || url.username !== '' || url.password !== '') return false;
  return url.protocol === 'https:' || (url.protocol === 'http:' && isLoopback(url));
}
const isLoopback = (url: URL): boolean => ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname);

/** The same address. A program on this computer listens on a new port every time, so its port may differ. */
function sameRedirect(registered: string, asked: string): boolean {
  if (registered === asked) return true;
  const [a, b] = [new URL(registered), new URL(asked)];
  if (!isLoopback(a) || a.protocol !== 'http:') return false;
  a.port = b.port;
  return a.href === b.href;
}

/**
 * Who may use the ledger through MCP. OAuth 2.1: a program registers, the owner allows it on a page here, and it trades
 * a one-time code for tokens. Only hashes of codes and tokens are stored.
 */
export class AgentAccess {
  constructor(private readonly sql: Sql) {
    sql.db.exec(`
      CREATE TABLE IF NOT EXISTS oauth_client (id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, redirects TEXT NOT NULL, created_at TEXT NOT NULL);
      CREATE TABLE IF NOT EXISTS oauth_code (
        hash TEXT PRIMARY KEY NOT NULL, client_id TEXT NOT NULL, redirect TEXT NOT NULL, challenge TEXT NOT NULL, scope TEXT NOT NULL,
        expires_at TEXT NOT NULL, agent_id TEXT
      );
      CREATE TABLE IF NOT EXISTS agent (
        id TEXT PRIMARY KEY NOT NULL, client_id TEXT NOT NULL, name TEXT NOT NULL, scope TEXT NOT NULL, created_at TEXT NOT NULL, last_used_at TEXT
      );
      CREATE TABLE IF NOT EXISTS agent_token (
        hash TEXT PRIMARY KEY NOT NULL, agent_id TEXT NOT NULL REFERENCES agent(id) ON DELETE CASCADE,
        kind TEXT NOT NULL CHECK (kind IN ('access', 'refresh', 'upload')), expires_at TEXT NOT NULL, used_at TEXT
      );
    `);
  }

  /** Returns null when too many programs have registered. Those that nobody allowed are forgotten after a day. */
  register(name: string, redirects: readonly string[]): Client | null {
    return this.sql.write(() => {
      this.sql.run(
        'DELETE FROM oauth_client WHERE created_at < ? AND id NOT IN (SELECT client_id FROM agent)',
        new Date(Date.now() - DAY).toISOString(),
      );
      if ((this.sql.one<{ n: number }>('SELECT count(*) AS n FROM oauth_client')?.n ?? 0) >= MOST_CLIENTS) return null;
      const client = { id: newId(), name: name.trim().slice(0, 80) || 'AI agent', redirects };
      this.sql.insert('oauth_client', { ...client, redirects: JSON.stringify(redirects), created_at: now() });
      return client;
    });
  }

  client(id: string): Client | undefined {
    const row = this.sql.one<{ id: string; name: string; redirects: string }>(
      'SELECT id, name, redirects FROM oauth_client WHERE id = ?',
      id,
    );
    return row && { id: row.id, name: row.name, redirects: JSON.parse(row.redirects) as string[] };
  }

  accepts(client: Client, redirect: string): boolean {
    return isRedirect(redirect) && client.redirects.some((known) => sameRedirect(known, redirect));
  }

  /** The owner said yes. The code works once, for five minutes. */
  allow(request: Request_): string {
    const code = secret();
    this.sql.run('DELETE FROM oauth_code WHERE expires_at < ?', new Date(Date.now() - DAY).toISOString());
    this.sql.insert('oauth_code', {
      hash: digest(code),
      client_id: request.clientId,
      redirect: request.redirect,
      challenge: request.challenge,
      scope: request.scope,
      expires_at: after(LIFE.code),
      agent_id: null,
    });
    return code;
  }

  /** Trades a code for tokens. A code that is used again was stolen, so what it gave access to ends. */
  redeem(code: string, clientId: string, redirect: string, verifier: string): Tokens | null {
    return this.sql.write(() => {
      const row = this.sql.one<{
        hash: string;
        client_id: string;
        redirect: string;
        challenge: string;
        scope: string;
        expires_at: string;
        agent_id: string | null;
      }>('SELECT * FROM oauth_code WHERE hash = ?', digest(code));
      if (!row) return null;
      if (row.agent_id !== null) {
        this.disconnect(row.agent_id);
        return null;
      }
      const proof = Buffer.from(createHash('sha256').update(verifier).digest('base64url'));
      const wanted = Buffer.from(row.challenge);
      const proven = proof.length === wanted.length && timingSafeEqual(proof, wanted);
      if (!proven || row.client_id !== clientId || row.redirect !== redirect || row.expires_at < now()) return null;
      const id = newId();
      const name = this.client(clientId)?.name ?? 'AI agent';
      this.sql.insert('agent', { id, client_id: clientId, name, scope: row.scope, created_at: now(), last_used_at: null });
      this.sql.run('UPDATE oauth_code SET agent_id = ? WHERE hash = ?', id, row.hash);
      return this.issue(id, row.scope);
    });
  }

  refresh(token: string, clientId: string): Tokens | null {
    return this.sql.write(() => {
      const row = this.sql.one<{
        agent_id: string;
        client_id: string;
        scope: string;
        used_at: string | null;
        expires_at: string;
      }>(
        `SELECT t.agent_id, a.client_id, a.scope, t.used_at, t.expires_at FROM agent_token t JOIN agent a ON a.id = t.agent_id
         WHERE t.hash = ? AND t.kind = 'refresh'`,
        digest(token),
      );
      if (!row || row.client_id !== clientId || row.expires_at < now()) return null;
      if (row.used_at !== null && Date.parse(row.used_at) < Date.now() - RETRY) {
        this.disconnect(row.agent_id);
        return null;
      }
      this.sql.run('UPDATE agent_token SET used_at = coalesce(used_at, ?) WHERE hash = ?', now(), digest(token));
      return this.issue(row.agent_id, row.scope);
    });
  }

  private issue(agentId: string, scope: string): Tokens {
    this.sql.run('DELETE FROM agent_token WHERE expires_at < ?', now());
    return {
      access: this.add(agentId, 'access'),
      refresh: this.add(agentId, 'refresh'),
      scope,
      seconds: LIFE.access / 1000,
    };
  }

  private add(agentId: string, kind: 'access' | 'refresh' | 'upload'): string {
    const token = secret();
    this.sql.insert('agent_token', {
      hash: digest(token),
      agent_id: agentId,
      kind,
      expires_at: after(LIFE[kind]),
      used_at: null,
    });
    return token;
  }

  /** A token for the agent's own scripts, which send many files without going through the conversation. */
  uploadToken(agentId: string): { readonly token: string; readonly expiresAt: string } {
    return { token: this.add(agentId, 'upload'), expiresAt: after(LIFE.upload) };
  }

  agent(token: string, kind: 'access' | 'upload'): Agent | undefined {
    const found = this.sql.one<Agent>(
      `SELECT a.id, a.name, a.scope, a.created_at, a.last_used_at FROM agent_token t JOIN agent a ON a.id = t.agent_id
       WHERE t.hash = ? AND t.kind = ? AND t.expires_at > ?`,
      digest(token),
      kind,
      now(),
    );
    // Once a minute is enough to say when it was last here.
    if (found && (found.last_used_at ?? '') < new Date(Date.now() - MINUTE).toISOString())
      this.sql.run('UPDATE agent SET last_used_at = ? WHERE id = ?', now(), found.id);
    return found;
  }

  agents(): Agent[] {
    return this.sql.all('SELECT id, name, scope, created_at, last_used_at FROM agent ORDER BY created_at DESC');
  }

  /** Ends its access at once. What it entered stays. */
  disconnect(id: string): void {
    this.sql.run('DELETE FROM agent WHERE id = ?', id);
  }

  /** For a program that signs itself out. */
  revoke(token: string): void {
    const row = this.sql.one<{ agent_id: string }>('SELECT agent_id FROM agent_token WHERE hash = ?', digest(token));
    if (row) this.disconnect(row.agent_id);
  }
}
