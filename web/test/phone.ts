import type { ChangeRow } from '../src/db/model.js';
import { OLDEST } from '../src/ledger/seed.js';
import { type Change, KINDS, type Kind, Replica } from '../src/sync/replica.js';
import type { PullResult, PushResult, Status } from '../src/sync/routes.js';
import { Fixture } from './fixture.js';
import { PASSWORD, type TestServer } from './server.js';

const TOLERANCE = 5000;

/** A phone with its own ledger that syncs by the same steps as SyncClient.kt. */
export class Phone extends Fixture {
  private readonly replica = new Replica(this.sql);
  private cursor = 0;
  private sent = 0;
  token = '';

  constructor(
    private readonly server: TestServer,
    private readonly clockError = 0,
  ) {
    super();
  }

  async connect(name = 'Phone'): Promise<this> {
    const response = await this.call('/api/devices', { password: PASSWORD, name });
    this.token = ((await response.json()) as { token: string }).token;
    return this;
  }

  call(path: string, body: unknown, method = 'POST'): Promise<Response> {
    return fetch(this.server.origin + path, {
      method,
      headers: { 'content-type': 'application/json', authorization: `Bearer ${this.token}` },
      ...(method === 'GET' ? {} : { body: JSON.stringify(body) }),
    });
  }

  /** Changes made here that have not been sent, each after the records it refers to. */
  private unsent(): ChangeRow[] {
    const parents = new Map(
      this.sql
        .all<{ id: string; parent_id: string | null }>('SELECT id, parent_id FROM category')
        .map((row) => [row.id, row.parent_id]),
    );
    const depth = (id: string | null | undefined): number => (id ? 1 + depth(parents.get(id)) : 0);
    const rank = (row: ChangeRow): number =>
      Object.keys(KINDS).indexOf(row.kind) * 100 + (row.kind === 'category' ? depth(row.record_id) : 0);
    return this.sql
      .all<ChangeRow>('SELECT * FROM sync_change WHERE seq > ? AND origin IS NULL ORDER BY seq', this.sent)
      .sort((a, b) => rank(a) - rank(b) || a.seq - b.seq);
  }

  private async ask<T>(path: string, body?: unknown): Promise<T> {
    const response = await this.call(path, body, body === undefined ? 'GET' : 'POST');
    if (!response.ok) throw new Error(`Sync answered ${response.status}: ${await response.text()}`);
    return (await response.json()) as T;
  }

  private clock(): number {
    return Date.now() + this.clockError;
  }

  /** Sends local changes, takes the server's answer for the ones it refused, then collects everything new. */
  async sync(
    options: { readonly chunk?: number; readonly loseAnswers?: boolean; readonly whileSyncing?: () => void } = {},
  ): Promise<PullResult> {
    const chunk = options.chunk ?? 200;
    const asked = this.clock();
    const status = await this.ask<Status>(`/api/status?after=${this.cursor}`);
    const answered = this.clock();
    const server = Date.parse(status.clock);
    const offset = server < asked - TOLERANCE ? server - asked : server > answered + TOLERANCE ? server - answered : 0;
    const shift = (change: Change, by: number): Change =>
      by === 0 || change.changedAt < '1971'
        ? change
        : { ...change, changedAt: new Date(Date.parse(change.changedAt) + by).toISOString() };

    const outgoing = this.unsent();
    const sent = Math.max(this.sent, ...outgoing.map((row) => row.seq));
    const incoming: Change[] = [];
    for (let start = 0; start < outgoing.length; start += chunk) {
      const changes = outgoing.slice(start, start + chunk).map((row) => shift(this.replica.read(row), offset));
      incoming.push(...(await this.ask<PushResult>('/api/changes', { changes })).changes);
    }
    options.whileSyncing?.();
    let cursor = this.cursor;
    let page: PullResult;
    do {
      page = await this.ask<PullResult>(`/api/changes?after=${cursor}`);
      incoming.push(...page.changes);
      cursor = page.cursor;
    } while (page.more);
    if (options.loseAnswers) throw new Error('Connection lost');

    // Records changed here since the changes were sent wait for the next sync, when the server decides.
    const changedMeanwhile = (kind: Kind, id: string): boolean => {
      const row = this.replica.journal(kind, id);
      return row !== undefined && row.origin === null && row.seq > sent;
    };
    let waiting = false;
    this.replica.receive(() => {
      for (const change of incoming) {
        const rivals = this.replica.rivals(change);
        if (changedMeanwhile(change.kind, change.id) || rivals.some(({ id }) => changedMeanwhile(change.kind, id))) {
          waiting = true;
          continue;
        }
        // The server has already removed these; their removal is further on in what it sends.
        for (const { id } of rivals) this.sql.run(`DELETE FROM ${KINDS[change.kind].table} WHERE id = ?`, id);
        this.replica.store(shift(change, -offset), 'server');
      }
    });
    if (!waiting) this.cursor = cursor;
    this.sent = sent;
    return page;
  }

  /** The whole ledger as text, for comparing devices. Journals and their order differ by design. */
  dump(): string {
    return dump(this.sql);
  }
}

export function dump(sql: Fixture['sql']): string {
  const tables = sql.all<{ name: string }>(
    "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'sync_%' ORDER BY name",
  );
  // Each device creates the built-in records itself, so until someone edits one, its creation time differs.
  const untouched = new Set(
    sql.all<{ id: string }>('SELECT record_id AS id FROM sync_change WHERE changed_at = ?', OLDEST).map((row) => row.id),
  );
  const line = (row: Readonly<Record<string, unknown>>): string =>
    JSON.stringify(untouched.has(String(row['id'])) ? { ...row, created_at: null, updated_at: null } : row);
  return tables
    .map(({ name }) => `${name}\n${sql.all<Record<string, unknown>>(`SELECT * FROM ${name}`).map(line).sort().join('\n')}`)
    .join('\n\n');
}
