import { createHash, randomBytes } from 'node:crypto';
import { Client, StreamableHTTPClientTransport } from '@modelcontextprotocol/client';
import { type Browser, formFields, type TestServer } from './server.js';

export const REDIRECT = 'http://localhost:33418/callback';
export const post = (url: string, body: Record<string, string>) =>
  fetch(url, { method: 'POST', body: new URLSearchParams(body), redirect: 'manual' });

export async function register(origin: string, redirects: readonly string[] = [REDIRECT]) {
  const response = await fetch(`${origin}/oauth/register`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ client_name: 'Claude Code', redirect_uris: redirects, token_endpoint_auth_method: 'none' }),
  });
  return { status: response.status, body: (await response.json()) as { client_id: string } };
}

/** Everything from registering to the first tokens, as a program with a browser does it. */
export async function connect(server: TestServer, owner: Browser, access = 'write', clientId?: string) {
  const { origin } = server;
  const id = clientId ?? (await register(origin)).body.client_id;
  const verifier = randomBytes(32).toString('base64url');
  const challenge = createHash('sha256').update(verifier).digest('base64url');
  const ask = new URLSearchParams({
    response_type: 'code',
    client_id: id,
    redirect_uri: REDIRECT,
    code_challenge: challenge,
    code_challenge_method: 'S256',
    state: 'xyz',
    resource: `${origin}/mcp`,
  });
  const page = await owner.get(`/oauth/authorize?${ask}`);
  const answer = await owner.post('/oauth/authorize', { ...formFields(page.body, '/oauth/authorize'), access, answer: 'yes' });
  const back = new URL(answer.location ?? '');
  const code = back.searchParams.get('code') ?? '';
  const redeem = () =>
    post(`${origin}/oauth/token`, {
      grant_type: 'authorization_code',
      code,
      client_id: id,
      redirect_uri: REDIRECT,
      code_verifier: verifier,
      resource: `${origin}/mcp`,
    });
  const response = await redeem();
  const tokens = (await response.json()) as { access_token: string; refresh_token: string; scope: string; expires_in: number };
  return { id, page, back, code, verifier, response, tokens, redeem };
}

export type Call = <T = Record<string, unknown>>(name: string, args?: Record<string, unknown>) => Promise<T>;

/** An MCP client that is signed in already. */
export async function mcp(server: TestServer, token: string): Promise<{ client: Client; call: Call }> {
  const client = new Client({ name: 'test', version: '1' });
  await client.connect(
    new StreamableHTTPClientTransport(new URL(`${server.origin}/mcp`), {
      requestInit: { headers: { authorization: `Bearer ${token}` } },
    }),
  );
  const call: Call = async <T>(name: string, args: Record<string, unknown> = {}) => {
    const result = await client.callTool({ name, arguments: args });
    const [first] = result.content as { text: string }[];
    if (result.isError) throw new Error(first?.text);
    return (first?.text.startsWith('{') || first?.text.startsWith('[') ? JSON.parse(first.text) : first?.text) as T;
  };
  return { client, call };
}
