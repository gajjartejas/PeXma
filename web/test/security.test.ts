import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { escapeText, html } from '../src/views/html.js';
import { localPath } from '../src/web/http.js';
import { PASSWORD, TestServer } from './server.js';

let server: TestServer;
beforeAll(async () => {
  server = await TestServer.start();
});
afterAll(() => server.stop());

describe('sign-in', () => {
  it('keeps every page behind the login', async () => {
    for (const path of ['/', '/expenses', '/accounts', '/settings', '/backup']) {
      const result = await server.browser().get(path);
      expect(result.status, path).toBe(303);
      expect(result.location).toMatch(/^\/login/);
    }
  });

  it('accepts only the right password, and signs out', async () => {
    const browser = server.browser();
    expect((await browser.post('/login', { password: 'wrong' })).status).toBe(401);
    expect((await browser.get('/')).status).toBe(303);
    const ok = await browser.post('/login', { password: PASSWORD });
    expect(ok.status).toBe(303);
    expect(ok.headers.get('set-cookie')).toMatch(/HttpOnly.*SameSite=Lax/i);
    expect((await browser.get('/')).status).toBe(200);
  });

  it('returns only to pages on this site', () => {
    expect(localPath('/expenses?a=1')).toBe('/expenses?a=1');
    for (const bad of [
      '//evil.example',
      'https://evil.example',
      '/\\evil.example',
      'javascript:alert(1)',
      '',
      '/\t/evil.example',
      '/\n/evil.example',
      '/ /evil.example',
    ])
      expect(localPath(bad)).toBe('/');
  });

  it('lets only the person with the server log set the first password', async () => {
    const fresh = await TestServer.start({ password: false });
    const browser = fresh.browser();
    expect((await browser.get('/')).location).toBe('/setup');
    const data = { password: 'a long password', repeat: 'a long password' };
    expect((await browser.post('/setup', { ...data, code: '00000-00000' })).status).toBe(422);
    expect(
      (await browser.post('/setup', { code: fresh.context.auth.setupCode ?? '', password: 'short', repeat: 'short' })).status,
    ).toBe(422);
    expect((await browser.post('/setup', { ...data, code: fresh.context.auth.setupCode ?? '' })).location).toBe('/');
    expect((await browser.get('/')).status).toBe(200);
    expect((await fresh.browser().post('/setup', { ...data, code: fresh.context.auth.setupCode ?? '' })).location).toBe('/login');
    await fresh.stop();
  });

  it('blocks repeated wrong passwords, even with the right one afterwards', async () => {
    const guarded = await TestServer.start();
    const browser = guarded.browser();
    const statuses: number[] = [];
    for (let i = 0; i < 11; i++) statuses.push((await browser.post('/login', { password: `guess ${i}` })).status);
    expect(statuses.slice(0, 10).every((status) => status === 401)).toBe(true);
    expect(statuses[10]).toBe(429);
    expect((await browser.post('/login', { password: PASSWORD })).status).toBe(429);
    await guarded.stop();
  });
});

describe('protection of requests and pages', () => {
  it('refuses changes sent from another site', async () => {
    const browser = await server.signedIn();
    expect((await browser.post('/login', { password: PASSWORD }, { origin: 'https://evil.example' })).status).toBe(403);
    expect((await browser.post('/login', { password: PASSWORD }, { origin: 'null' })).status).toBe(403);
  });

  it('sends strict headers and never lets private pages be stored', async () => {
    const { headers } = await (await server.signedIn()).get('/');
    const policy = headers.get('content-security-policy') ?? '';
    expect(policy).toContain("default-src 'none'");
    expect(policy).not.toContain('unsafe');
    expect(headers.get('cache-control')).toBe('no-store');
    expect(headers.get('x-powered-by')).toBeNull();
    expect(headers.get('x-content-type-options')).toBe('nosniff');
  });

  it('escapes text and attributes', () => {
    const nasty = `"><script>alert('x')</script>&`;
    expect(html`<b title="${nasty}">${nasty}</b>`.value).not.toContain('<script>');
    expect(escapeText(nasty)).toBe('&quot;&gt;&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;&amp;');
  });

  it('stores no password or token in readable form', async () => {
    const browser = await server.signedIn();
    const dump = JSON.stringify([
      server.context.auth.devices(),
      ...['login', 'session', 'device'].map((table) =>
        (server.context.auth as unknown as { sql: { all(sql: string): unknown[] } }).sql.all(`SELECT * FROM ${table}`),
      ),
    ]);
    expect(dump).not.toContain(PASSWORD);
    expect(dump).not.toContain(browser.cookies.get('session') ?? 'missing');
  });
});
