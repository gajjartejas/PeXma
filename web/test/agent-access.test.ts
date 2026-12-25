import { Client, type OAuthClientProvider, StreamableHTTPClientTransport, UnauthorizedError } from '@modelcontextprotocol/client';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { connect, mcp, post, REDIRECT, register } from './agent.js';
import { type Browser, formFields, TestServer } from './server.js';

describe('letting an AI agent in', () => {
  let server: TestServer;
  let owner: Browser;
  beforeAll(async () => {
    server = await TestServer.start();
    owner = await server.signedIn();
  });
  afterAll(() => server.stop());

  const status = async (token: string) =>
    (
      await fetch(`${server.origin}/mcp`, {
        method: 'POST',
        headers: {
          authorization: `Bearer ${token}`,
          'content-type': 'application/json',
          accept: 'application/json, text/event-stream',
        },
        body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/list', params: {} }),
      })
    ).status;

  it('says how to sign in', async () => {
    const refused = await fetch(`${server.origin}/mcp`, { method: 'POST' });
    expect(refused.status).toBe(401);
    const header = refused.headers.get('www-authenticate') ?? '';
    const url = /resource_metadata="([^"]+)"/.exec(header)?.[1] ?? '';
    const resource = (await (await fetch(url)).json()) as { resource: string; authorization_servers: string[] };
    expect(resource).toMatchObject({ resource: `${server.origin}/mcp`, authorization_servers: [server.origin] });
    const about = (await (await fetch(`${server.origin}/.well-known/oauth-authorization-server`)).json()) as Record<
      string,
      unknown
    >;
    expect(about).toMatchObject({
      issuer: server.origin,
      code_challenge_methods_supported: ['S256'],
      token_endpoint_auth_methods_supported: ['none'],
      registration_endpoint: `${server.origin}/oauth/register`,
    });
  });

  it('registers only programs that return to a safe address', async () => {
    expect((await register(server.origin)).status).toBe(201);
    for (const bad of [
      'http://evil.example/cb',
      'javascript:alert(1)',
      'https://a.example/#x',
      'http://localhost.evil.example/',
      'nonsense',
    ])
      expect([bad, (await register(server.origin, [bad])).status]).toEqual([bad, 400]);
  });

  it('forgets programs that nobody allowed, but never one that was', async () => {
    const { agents } = server.context.auth;
    const { id } = await connect(server, owner);
    for (let count = 0; count < 250; count++) agents.register(`Program ${count}`, [REDIRECT]);
    expect(agents.client(id)?.name).toBe('Claude Code');
    const { sql } = server.context.auth as unknown as { sql: { one(text: string): { n: number } } };
    expect(sql.one('SELECT count(*) AS n FROM oauth_client').n).toBeLessThanOrEqual(201);
  });

  it('asks the owner, who must be signed in', async () => {
    const { client_id } = (await register(server.origin)).body;
    const ask = `/oauth/authorize?response_type=code&client_id=${client_id}&redirect_uri=${encodeURIComponent(REDIRECT)}&code_challenge=${'a'.repeat(43)}&code_challenge_method=S256&state=s`;
    expect((await server.browser().get(ask)).location).toMatch(/^\/login\?next=/);
    const page = await owner.get(ask);
    expect(page.body).toContain('Connect Claude Code?');
    expect(page.headers.get('content-security-policy')).toContain("form-action 'self' http://localhost:33418");
    // A program on this computer listens on another port each time.
    expect((await owner.get(ask.replace('33418', '40000'))).status).toBe(200);
    // Nobody is sent to an address that the program did not register.
    for (const wrong of [ask.replace('localhost', 'evil.example'), ask.replace(client_id, 'unknown')]) {
      const answer = await owner.get(wrong);
      expect([answer.status, answer.location]).toEqual([400, null]);
    }
    const plain = await owner.get(ask.replace('S256', 'plain'));
    expect(plain.location).toContain('error=invalid_request');
    const denied = await owner.submit(ask, { answer: 'no' }, '/oauth/authorize');
    expect(denied.location).toContain('error=access_denied');
    expect((await owner.post('/oauth/authorize', { client_id, redirect_uri: REDIRECT, answer: 'yes' })).status).toBe(403);
  });

  it('gives tokens for a code once, and new ones for a refresh token', async () => {
    const first = await connect(server, owner);
    expect(first.back.searchParams.get('state')).toBe('xyz');
    expect(first.back.searchParams.get('iss')).toBe(server.origin);
    expect(first.tokens.scope).toBe('ledger:read ledger:write');
    expect(await status(first.tokens.access_token)).toBe(200);
    expect(await status(first.tokens.refresh_token)).toBe(401);
    const refresh = (token: string, client = first.id) =>
      post(`${server.origin}/oauth/token`, { grant_type: 'refresh_token', refresh_token: token, client_id: client });
    expect((await refresh(first.tokens.refresh_token, 'another')).status).toBe(400);
    const second = (await (await refresh(first.tokens.refresh_token)).json()) as { access_token: string; refresh_token: string };
    expect(await status(second.access_token)).toBe(200);
    // The same code again means that somebody else has it too.
    expect((await first.redeem()).status).toBe(400);
    expect(await status(second.access_token)).toBe(401);
  });

  it('refuses a wrong proof, address, program or server', async () => {
    const { id, code, verifier } = await connect(server, owner);
    const good = { grant_type: 'authorization_code', code, client_id: id, redirect_uri: REDIRECT, code_verifier: verifier };
    for (const wrong of [
      { code_verifier: 'x'.repeat(43) },
      { redirect_uri: 'http://localhost:1/callback' },
      { client_id: 'other' },
      { resource: 'https://else.example/mcp' },
    ])
      expect((await post(`${server.origin}/oauth/token`, { ...good, ...wrong })).status).toBe(400);
    expect((await post(`${server.origin}/oauth/token`, { grant_type: 'password' })).status).toBe(400);
  });

  it('ends access at once, and notices a copied refresh token', async () => {
    const { tokens, id } = await connect(server, owner);
    const [agent] = server.context.auth.agents.agents();
    await owner.save('/agents', {}, `/agents/${agent?.id}/disconnect`);
    expect(await status(tokens.access_token)).toBe(401);
    const other = await connect(server, owner, 'write', id);
    const refresh = () =>
      post(`${server.origin}/oauth/token`, {
        grant_type: 'refresh_token',
        refresh_token: other.tokens.refresh_token,
        client_id: id,
      });
    expect((await refresh()).status).toBe(200);
    expect((await refresh()).status).toBe(200); // The answer was lost: asked again at once.
    const { sql } = server.context.auth as unknown as { sql: { run(text: string): void } };
    sql.run("UPDATE agent_token SET used_at = '2020-01-01T00:00:00.000Z' WHERE used_at IS NOT NULL");
    expect((await refresh()).status).toBe(400);
    expect(await status(other.tokens.access_token)).toBe(401);
  });

  it('shows an agent that may only read no tool that writes', async () => {
    const reader = await mcp(server, (await connect(server, owner, 'read')).tokens.access_token);
    const writer = await mcp(server, (await connect(server, owner)).tokens.access_token);
    const names = async ({ client }: typeof reader) => (await client.listTools()).tools;
    const [some, all] = [await names(reader), await names(writer)];
    expect(some.every((tool) => tool.annotations?.readOnlyHint === true)).toBe(true);
    expect(some.map((tool) => tool.name)).toContain('search_transactions');
    expect(all.length).toBeGreaterThan(some.length + 15);
    await expect(reader.call('save_account', { name: 'X', type: 'CASH' })).rejects.toThrow();
    expect((await reader.call<{ may_write: boolean }>('get_overview')).may_write).toBe(false);
  });

  it('works with the official client, which finds out everything by itself', async () => {
    const saved: Record<string, unknown> = {};
    let asked: URL | undefined;
    const keep = (name: string) => (value: unknown) => {
      saved[name] = value;
    };
    const provider = {
      redirectUrl: REDIRECT,
      clientMetadata: { client_name: 'Official', redirect_uris: [REDIRECT], token_endpoint_auth_method: 'none' },
      state: () => 'abc',
      clientInformation: () => saved['client'],
      saveClientInformation: keep('client'),
      tokens: () => saved['tokens'],
      saveTokens: keep('tokens'),
      redirectToAuthorization: (url: URL) => {
        asked = url;
      },
      saveCodeVerifier: keep('verifier'),
      codeVerifier: () => saved['verifier'],
      saveDiscoveryState: keep('discovery'),
      discoveryState: () => saved['discovery'],
    } as unknown as OAuthClientProvider;
    const transport = () => new StreamableHTTPClientTransport(new URL(`${server.origin}/mcp`), { authProvider: provider });
    const first = transport();
    await expect(new Client({ name: 'official', version: '1' }).connect(first)).rejects.toThrow(UnauthorizedError);
    expect(asked?.searchParams.get('resource')).toBe(`${server.origin}/mcp`);
    const path = `${asked?.pathname}${asked?.search}`;
    const page = await owner.get(path);
    const answer = await owner.post('/oauth/authorize', { ...formFields(page.body, '/oauth/authorize'), answer: 'yes' });
    await first.finishAuth(new URL(answer.location ?? '').searchParams);
    const client = new Client({ name: 'official', version: '1' });
    await client.connect(transport());
    expect((await client.listTools()).tools.length).toBeGreaterThan(20);
    expect(client.getInstructions()).toContain('get_import_guide');
  });

  it('refuses pages of other sites and unknown tokens', async () => {
    const { tokens } = await connect(server, owner);
    const call = (headers: Record<string, string>) =>
      fetch(`${server.origin}/mcp`, { method: 'POST', headers: { 'content-type': 'application/json', ...headers }, body: '{}' });
    expect((await call({ authorization: `Bearer ${tokens.access_token}`, origin: 'https://evil.example' })).status).toBe(403);
    expect((await call({ authorization: `Bearer ${'x'.repeat(43)}` })).status).toBe(401);
    // The owner's cookie does not open the address of agents.
    expect((await owner.request('/mcp', { method: 'POST', body: '{}' })).status).toBe(401);
    expect(
      (await fetch(`${server.origin}/mcp/files`, { method: 'POST', headers: { authorization: `Bearer ${tokens.access_token}` } }))
        .status,
    ).toBe(401);
  });
});
