import { mkdtempSync } from 'node:fs';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createApp } from '../src/app.js';
import { loadConfig } from '../src/config.js';
import { Context } from '../src/context.js';
import { MIGRATIONS } from './fixture.js';

export const PASSWORD = 'correct horse battery';

/** The real app on a free port, with a browser-like client that keeps cookies. */
export class TestServer {
  private constructor(
    readonly context: Context,
    private readonly server: Server,
    readonly origin: string,
  ) {}

  static async start(options: { readonly password?: boolean; readonly heifDec?: string } = {}): Promise<TestServer> {
    const env = {
      NODE_ENV: 'test',
      DATA_DIR: mkdtempSync(join(tmpdir(), 'web-')),
      MIGRATIONS_DIR: MIGRATIONS,
      HEIF_DEC: options.heifDec ?? 'not-installed',
    };
    const context = new Context(loadConfig(env));
    if (options.password !== false) await context.auth.setPassword(PASSWORD);
    const server = createApp(context).listen(0);
    await new Promise((resolve) => server.once('listening', resolve));
    const origin = `http://localhost:${(server.address() as AddressInfo).port}`;
    Object.assign(context.config, { origin });
    return new TestServer(context, server, origin);
  }

  browser(): Browser {
    return new Browser(this.origin);
  }

  async signedIn(): Promise<Browser> {
    const browser = this.browser();
    await browser.post('/login', { password: PASSWORD });
    return browser;
  }

  async stop(): Promise<void> {
    this.server.closeAllConnections();
    await new Promise((resolve) => this.server.close(resolve));
    this.context.close();
  }
}

export type FormData_ = Readonly<Record<string, string | readonly string[]>>;

export class Browser {
  readonly cookies = new Map<string, string>();

  constructor(readonly origin: string) {}

  async request(
    path: string,
    init: RequestInit = {},
  ): Promise<{ status: number; body: string; location: string | null; headers: Headers }> {
    const response = await fetch(this.origin + path, {
      redirect: 'manual',
      ...init,
      headers: {
        origin: this.origin,
        cookie: [...this.cookies].map(([name, value]) => `${name}=${value}`).join('; '),
        ...(init.headers as Record<string, string>),
      },
    });
    for (const line of response.headers.getSetCookie()) {
      const [pair = ''] = line.split(';');
      const at = pair.indexOf('=');
      if (/expires=Thu, 01 Jan 1970/i.test(line)) this.cookies.delete(pair.slice(0, at));
      else this.cookies.set(pair.slice(0, at), pair.slice(at + 1));
    }
    return {
      status: response.status,
      body: await response.text(),
      location: response.headers.get('location'),
      headers: response.headers,
    };
  }

  get(path: string) {
    return this.request(path);
  }

  post(path: string, data: FormData_, headers: Record<string, string> = {}) {
    const body = new URLSearchParams();
    for (const [name, value] of Object.entries(data))
      for (const item of typeof value === 'string' ? [value] : value) body.append(name, item);
    return this.request(path, { method: 'POST', body, headers });
  }

  /** Loads a page's form, fills in fields the way a person would, and sends every field the page contains. */
  async submit(path: string, changes: FormData_ = {}, action = path.split('?')[0] ?? path) {
    const page = await this.get(path);
    if (page.status !== 200) throw new Error(`${path} answered ${page.status}: ${text(page.body).slice(0, 300)}`);
    return this.post(action, { ...formFields(page.body, action), ...changes });
  }

  /** Submits, expects success, and returns the page it leads to. */
  async save(path: string, changes: FormData_ = {}, action?: string): Promise<string> {
    const result = await this.submit(path, changes, action);
    if (result.status !== 303)
      throw new Error(
        `${path} was not saved (${result.status}): ${/role="alert">.*?<div>(.*?)<\/div>/s.exec(result.body)?.[1] ?? text(result.body).slice(0, 400)}`,
      );
    return result.location ?? '';
  }
}

const decode = (value: string): string =>
  value
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&amp;/g, '&');
export const text = (body: string): string =>
  decode(body.replace(/<(script|style|svg)[\s\S]*?<\/\1>/g, '').replace(/<[^>]+>/g, ' '))
    .replace(/\s+/g, ' ')
    .trim();

/** The values a browser would send for the form with this action. */
export function formFields(body: string, action: string): Record<string, string[]> {
  const form = [...body.matchAll(/<form\b([^>]*)>([\s\S]*?)<\/form>/g)].find(
    (match) =>
      /method="post"/.test(match[1] ?? '') && decode(/action="([^"]*)"/.exec(match[1] ?? '')?.[1] ?? '').split('?')[0] === action,
  );
  if (!form) throw new Error(`No form posts to ${action}`);
  const fields: Record<string, string[]> = {};
  const add = (name: string, value: string): void => {
    fields[name] = [...(fields[name] ?? []), value];
  };
  const attribute = (tag: string, name: string): string | undefined => {
    const match = new RegExp(`\\s${name}(?:="([^"]*)")?(?=[\\s>])`).exec(tag);
    return match ? decode(match[1] ?? '') : undefined;
  };
  const controls = /<input\b[^>]*>|<(textarea|select)\b[^>]*>([\s\S]*?)<\/\1>/g;
  for (const [tag, kind, inner] of (form[2] ?? '').matchAll(controls)) {
    const open = tag.slice(0, tag.indexOf('>') + 1);
    const name = attribute(open, 'name');
    if (name === undefined || attribute(open, 'disabled') !== undefined) continue;
    if (kind === 'textarea') add(name, decode(inner ?? ''));
    else if (kind === 'select') {
      const options = [...(inner ?? '').matchAll(/<option[^>]*>/g)].map(([option]) => option);
      const chosen = options.find((option) => attribute(option, 'selected') !== undefined) ?? options[0];
      if (chosen) add(name, attribute(chosen, 'value') ?? '');
    } else {
      const type = attribute(open, 'type');
      if (type === 'file' || ((type === 'radio' || type === 'checkbox') && attribute(open, 'checked') === undefined)) continue;
      add(name, attribute(open, 'value') ?? '');
    }
  }
  return fields;
}
