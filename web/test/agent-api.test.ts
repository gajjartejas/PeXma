import { createHash } from 'node:crypto';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Router } from 'express';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
import { oauthRoutes } from '../src/agent/oauth.js';
import { agentRoutes } from '../src/agent/routes.js';
import { connect } from './agent.js';
import { type Ids, request, STEPS, send, TODAY } from './agent-scenario.js';
import { GROUPS, openapi, type Shown, type Tool } from './openapi.js';
import { type Browser, TestServer } from './server.js';

const FILE = join(import.meta.dirname, '../openapi.json');
const parsed = (text: string): unknown => (text.startsWith('{') || text.startsWith('[') ? JSON.parse(text) : text);
/** What a step expects, with 'any' for whatever text is there and 'text:' for how a long text starts. */
const like = (value: unknown): unknown =>
  value === 'any'
    ? expect.any(String)
    : typeof value === 'string' && value.startsWith('text:')
      ? expect.stringContaining(value.slice(5))
      : Array.isArray(value)
        ? value.map(like)
        : typeof value === 'object' && value !== null
          ? Object.fromEntries(Object.entries(value).map(([key, inner]) => [key, like(inner)]))
          : value;

describe('every MCP tool', () => {
  let server: TestServer;
  let token: string;
  const ids: Ids = {};
  const calls = new Map<string, { args: object; answer: object; refusal?: object }>();

  beforeAll(async () => {
    vi.useFakeTimers({ toFake: ['Date'], now: new Date(TODAY) });
    server = await TestServer.start();
    token = (await connect(server, await server.signedIn())).tokens.access_token;
  });
  afterAll(async () => {
    vi.useRealTimers();
    await server.stop();
  });

  for (const step of STEPS) {
    it(`${step.tool} answers${step.quiet ? ' (to prepare the next)' : ''}`, async () => {
      vi.setSystemTime(Date.now() + 1000);
      const args = step.args(ids);
      const answer = await send(server, token, request(step.tool, args));
      if (!step.quiet) calls.set(step.tool, { args, answer: answer.body });
      const text = answer.body.result?.content[0]?.text ?? '';
      expect([answer.status, answer.type, answer.body.result?.isError ?? false, answer.body.error]).toEqual([
        200,
        'application/json',
        false,
        undefined,
      ]);
      const result = parsed(text);
      if (typeof step.expect === 'string') expect(result).toEqual(like(step.expect));
      else expect(result).toMatchObject(like(step.expect) as object);
      Object.assign(ids, step.keep?.(result as never));
    });
    const { refuse } = step;
    if (refuse)
      it(`${step.tool} refuses what is wrong, and says why`, async () => {
        const before = server.context.engine().data.events.length;
        const answer = await send(server, token, request(step.tool, refuse[0](ids)));
        const call = calls.get(step.tool);
        if (call) call.refusal = answer.body;
        expect(answer.body.result?.isError).toBe(true);
        expect(answer.body.result?.content[0]?.text).toContain(refuse[1]);
        expect(server.context.engine().data.events.length).toBe(before);
      });
  }

  const listed = async () => {
    const [tools, hello] = await Promise.all([
      send(server, token, { jsonrpc: '2.0', id: 1, method: 'tools/list', params: {} }),
      send(server, token, HELLO),
    ]);
    return {
      tools: (tools.body.result as unknown as { tools: Tool[] }).tools,
      instructions: (hello.body.result as unknown as { instructions: string }).instructions,
    };
  };

  it('is covered here, down to the last one', async () => {
    const names = (await listed()).tools.map((tool) => tool.name).sort();
    expect([...calls.keys()].sort()).toEqual(names);
    expect(
      Object.values(GROUPS)
        .flatMap((group) => group.tools)
        .sort(),
    ).toEqual(names);
    // Only a tool that takes nothing at all has nothing to refuse.
    expect([...calls].filter(([, call]) => !call.refusal).map(([name]) => name)).toEqual([
      'get_import_guide',
      'get_upload_access',
    ]);
  });

  it('is described in openapi.json as it is', async () => {
    const { tools, instructions } = await listed();
    const known = new Map<string, string>();
    /** Every ID is another one each time, and long lists would hide the rest. */
    const plain = (value: unknown): unknown => {
      if (typeof value === 'string') {
        const text = /^[[{]/.test(value) ? JSON.stringify(plain(JSON.parse(value))) : value;
        return (text.length > 1500 && !/^[[{]/.test(text) ? `${text.slice(0, 1500)} …` : text)
          .replaceAll(ids['upload'] ?? '-', 'YOUR_UPLOAD_TOKEN')
          .replaceAll(server.origin, 'http://localhost:8090')
          .replace(/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/g, (id) => {
            const name = known.get(id) ?? `00000000-0000-4000-8000-${String(known.size + 1).padStart(12, '0')}`;
            known.set(id, name);
            return name;
          });
      }
      if (Array.isArray(value)) return value.slice(0, 4).map(plain);
      if (typeof value !== 'object' || value === null) return value;
      return Object.fromEntries(Object.entries(value).map(([key, inner]) => [key, plain(inner)]));
    };
    const shown = new Map([...calls].map(([name, call]) => [name, plain(call) as Shown]));
    const spec = openapi(tools, shown, plain(instructions) as string);
    const text = `${JSON.stringify(spec, null, 2)}\n`;
    if (process.env['UPDATE_OPENAPI']) writeFileSync(FILE, text);
    expect(existsSync(FILE), 'Run npm run openapi').toBe(true);
    expect(JSON.parse(readFileSync(FILE, 'utf8')), 'The API has changed. Run npm run openapi').toEqual(JSON.parse(text));
  });
});

const HELLO = {
  jsonrpc: '2.0',
  id: 1,
  method: 'initialize',
  params: { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'test', version: '1' } },
};

describe('the addresses of the API', () => {
  let server: TestServer;
  let owner: Browser;
  let token: string;
  let upload: string;
  const sha = (text: string) => createHash('sha256').update(text).digest('hex');
  const script = async (method: string, path: string, body?: unknown, key = upload) => {
    const response = await fetch(`${server.origin}/mcp${path}`, {
      method,
      headers: {
        ...(key && { authorization: `Bearer ${key}` }),
        ...(typeof body === 'object' && { 'content-type': 'application/json' }),
      },
      ...(body !== undefined && { body: typeof body === 'string' ? body : JSON.stringify(body) }),
    });
    const text = await response.text();
    return { status: response.status, body: parsed(text) as never as Record<string, unknown>, headers: response.headers };
  };

  beforeAll(async () => {
    server = await TestServer.start();
    owner = await server.signedIn();
    token = (await connect(server, owner)).tokens.access_token;
    const made = await send(server, token, request('get_upload_access', {}));
    upload = (JSON.parse(made.body.result?.content[0]?.text ?? '') as { token: string }).token;
    await send(server, token, request('save_account', { name: 'Bank', type: 'BANK_ACCOUNT', last_digits: '1111' }));
  });
  afterAll(() => server.stop());

  it('speaks the protocol, in events or in plain JSON', async () => {
    const hello = await send(server, token, HELLO);
    expect(hello.body.result).toMatchObject({ protocolVersion: '2025-06-18', serverInfo: { name: 'my-expenses' } });
    const ping = { jsonrpc: '2.0', id: 7, method: 'ping' };
    expect(await send(server, token, ping)).toEqual({
      status: 200,
      type: 'application/json',
      body: { jsonrpc: '2.0', id: 7, result: {} },
    });
    expect((await send(server, token, ping, { accept: '*/*' })).type).toBe('application/json');
    expect((await send(server, token, ping, { accept: 'application/json, text/event-stream' })).type).toBe('text/event-stream');
    const two = await send(server, token, [ping, { ...ping, id: 8 }]);
    expect(two.body).toEqual([
      { jsonrpc: '2.0', id: 7, result: {} },
      { jsonrpc: '2.0', id: 8, result: {} },
    ]);
    expect((await send(server, token, { jsonrpc: '2.0', method: 'notifications/initialized' })).status).toBe(202);
  });

  it('says what is wrong with a request', async () => {
    const ask = async (body: unknown, headers = {}) => {
      const answer = await send(server, token, body, headers);
      return [answer.status, answer.body.error];
    };
    expect(await ask(request('no_such_tool', {}))).toMatchObject([200, { code: -32602, message: 'Tool no_such_tool not found' }]);
    expect(await ask({ jsonrpc: '2.0', id: 1, method: 'no/such' })).toMatchObject([200, { code: -32601 }]);
    expect((await ask('{'))[0]).toBe(400);
    expect((await ask('{}', { 'content-type': 'text/plain' }))[0]).toBe(415);
    expect((await ask(request('get_overview', { text: 'x'.repeat(4_300_000) })))[0]).toBe(413);
    for (const method of ['GET', 'DELETE']) expect((await script(method, '', undefined, token)).status).toBe(405);
  });

  it('lets nobody in without the right token', async () => {
    for (const [method, path] of [
      ['POST', ''],
      ['POST', '/files'],
      ['POST', '/import'],
      ['PUT', '/documents'],
      ['GET', '/documents/x'],
    ] as const) {
      const other = path === '' ? upload : token; // The token for scripts does not open the tools, and the other way round.
      for (const key of ['', 'x'.repeat(43), other])
        expect([path, (await script(method, path, undefined, key)).status]).toEqual([path, 401]);
    }
    const reader = (await connect(server, owner, 'read')).tokens.access_token;
    for (const tool of ['save_account', 'import_file', 'undo_import', 'get_upload_access'])
      expect((await send(server, reader, request(tool, {}))).body.error?.message).toBe(`Tool ${tool} not found`);
    expect((await send(server, token, HELLO, { origin: 'https://elsewhere.example' })).status).toBe(403);
  });

  it('takes the lines of a file once, and tells known files from new ones', async () => {
    const file = { sha256: sha('one'), name: 'one.csv', kind: 'other', account: '1111' };
    const rows = [
      { key: '1', type: 'purchase', date: '2026-10-05', amount: '120', text: 'TEA' },
      { key: '2', type: 'purchase', date: '2026-10-06', amount: '80', text: 'BUS' },
    ];
    const check = () => script('POST', '/files', { files: [{ sha256: file.sha256, name: file.name }] });
    const dry = await script('POST', '/import', { file, rows, dry_run: true });
    expect([dry.status, server.context.engine().data.events.length]).toEqual([200, 0]);
    expect((await check()).body).toEqual({ new: ['one.csv'] });
    expect((await script('POST', '/import', { file, rows })).body).toMatchObject({ status: 'done', saved: 2, open: [] });
    expect((await script('POST', '/import', { file, rows })).body).toMatchObject({ saved: 0, already: 2 });
    expect(server.context.engine().data.events.length).toBe(2);
    expect((await check()).body).toEqual({ done: ['one.csv'] });
  });

  it('refuses lines and files that are wrong, and enters nothing', async () => {
    const file = { name: 'two.csv', kind: 'other', account: '1111' };
    const row = { key: '1', type: 'purchase', date: '2026-10-05', amount: '120' };
    const send_ = async (body: unknown) => {
      const { status, body: answer } = await script('POST', '/import', body);
      return [status, answer['error']];
    };
    expect(await send_({ file, rows: [{ ...row, date: '5 Oct' }] })).toEqual([400, 'rows.0.date: Use YYYY-MM-DD']);
    expect(await send_({ rows: [] })).toMatchObject([400, expect.stringContaining('file')]);
    expect(await send_({ file: { ...file, account: '9999' }, rows: [row] })).toMatchObject([
      422,
      expect.stringContaining('9999'),
    ]);
    expect(await send_({ file, rows: [row, row] })).toMatchObject([422, expect.stringContaining('same key')]);
    expect((await script('POST', '/files', { files: [{ sha256: 'short', name: 'x' }] })).status).toBe(400);
    expect(server.context.engine().data.events.length).toBe(2);
  });

  it('keeps a file and gives it back unchanged', async () => {
    const bytes = '%PDF-1.7 made up \u20b9';
    const put = (query: string, body = bytes) => script('PUT', `/documents?${query}`, body);
    const kept = await put(`name=bill.pdf&tag=BILL&sha256=${sha(bytes)}`);
    expect(kept).toMatchObject({ status: 200, body: { name: 'bill.pdf', tag: 'BILL', type: 'application/pdf' } });
    const back = await fetch(`${server.origin}/mcp/documents/${kept.body['id']}`, {
      headers: { authorization: `Bearer ${upload}` },
    });
    expect([back.status, await back.text()]).toEqual([200, bytes]);
    expect((await put('name=again.pdf')).body['id']).toBe(kept.body['id']);
    // Claude gets a PDF as a file.
    const read = await send(server, token, request('read_document', { id: kept.body['id'] }));
    expect(read.body.result?.content[1]).toMatchObject({
      type: 'resource',
      resource: { mimeType: 'application/pdf', blob: Buffer.from(bytes).toString('base64') },
    });

    expect((await put('name=x.pdf&tag=NONSENSE')).status).toBe(400);
    expect((await put('name=x.pdf', '')).status).toBe(400);
    expect((await put(`name=x.pdf&sha256=${sha('other')}`, 'something')).status).toBe(422);
    expect((await put('name=x.pdf&transaction=unknown', 'something else')).status).toBe(422);
    expect((await script('GET', '/documents/unknown')).status).toBe(404);
    const { maxUploadBytes } = server.context.config;
    Object.assign(server.context.config, { maxUploadBytes: 10 });
    expect((await put('name=big.pdf', 'more than ten bytes')).status).toBe(413);
    Object.assign(server.context.config, { maxUploadBytes });
  });

  // The description --------------------------------------------------------------------------------------------------------------

  type Operation = {
    operationId: string;
    tags: string[];
    security?: Record<string, string[]>[];
    parameters?: { name: string; in: string }[];
    responses: Record<string, unknown>;
  };
  const spec = () =>
    JSON.parse(readFileSync(FILE, 'utf8')) as {
      openapi: string;
      tags: { name: string }[];
      paths: Record<string, Record<string, Operation>>;
      components: Record<string, Record<string, unknown>>;
    };

  it('has a description that holds together', () => {
    const file = spec();
    expect(file.openapi).toBe('3.1.0');
    const operations = Object.entries(file.paths).flatMap(([path, item]) =>
      Object.entries(item).map(([method, operation]) => ({ path, method, operation })),
    );
    const names = operations.map(({ operation }) => operation.operationId);
    expect(new Set(names).size).toBe(names.length);
    const tags = new Set(file.tags.map((tag) => tag.name));
    for (const { path, operation } of operations) {
      expect(path).toMatch(/^\/[^?]*$/);
      expect(Object.keys(operation.responses).length).toBeGreaterThan(0);
      expect(operation.tags.every((tag) => tags.has(tag))).toBe(true);
      for (const scheme of (operation.security ?? []).flatMap((one) => Object.keys(one)))
        expect(file.components['securitySchemes']).toHaveProperty(scheme);
      const inPath = [...path.matchAll(/\{(\w+)\}/g)].map(([, name]) => name);
      expect((operation.parameters ?? []).filter((one) => one.in === 'path').map((one) => one.name)).toEqual(inPath);
    }
    const refs = [...JSON.stringify(file).matchAll(/"\$ref":"#\/([^"]+)"/g)].map(([, path = '']) => path.split('/'));
    expect(refs.length).toBeGreaterThan(100);
    for (const path of refs)
      expect(
        path.reduce<unknown>((at, key) => (at as Record<string, unknown> | undefined)?.[key], file),
        path.join('/'),
      ).toBeDefined();
    // No real token or address of a computer got into the examples.
    expect(JSON.stringify(file)).not.toMatch(/localhost:(?!8090|33418)\d+/);
    expect(JSON.stringify(file)).not.toContain('/Users/');
  });

  it('describes every address that the server has, and no other', () => {
    const routes = (router: Router, at: string): string[] =>
      router.stack.flatMap(({ route }) =>
        route
          ? route.stack
              .map((layer) => layer.method)
              .filter((method, index, all) => all.indexOf(method) === index)
              .map((method) => `${method || 'post'} ${at}${route.path === '/' ? '' : route.path.replace(/:(\w+)/g, '{$1}')}`)
          : [],
      );
    const { context } = server;
    const real = [
      ...routes(agentRoutes(context, context.importer), '/mcp'),
      ...routes(oauthRoutes(context), ''),
      'get /oauth/authorize',
    ];
    const described = Object.entries(spec().paths).flatMap(([path, item]) =>
      path.includes('#') ? [] : Object.keys(item).map((method) => `${method} ${path}`),
    );
    expect(described.sort()).toEqual(real.sort());
  });
});
