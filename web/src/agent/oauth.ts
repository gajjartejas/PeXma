import { json, type Request, type Response, Router, urlencoded } from 'express';
import { rateLimit } from 'express-rate-limit';
import { z } from 'zod';
import type { Context } from '../context.js';
import { html } from '../views/html.js';
import { barePage } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { Fields } from '../web/fields.js';
import { HttpError, query, type Web } from '../web/http.js';
import { ALL_SCOPES, type Client, isRedirect, SCOPES } from './access.js';

/** The address an agent is given. It is also what its tokens are for. */
export const mcpUrl = (context: Context): string => `${context.config.origin}/mcp`;
export const metadataUrl = (context: Context): string => `${context.config.origin}/.well-known/oauth-protected-resource/mcp`;

const limited = (limit: number) =>
  rateLimit({ windowMs: 60_000, limit, standardHeaders: 'draft-8', legacyHeaders: false, message: { error: 'slow_down' } });

const registration = z.object({
  redirect_uris: z.array(z.string().max(500).refine(isRedirect)).min(1).max(10),
  client_name: z.string().max(200).optional(),
});

/** What programs ask without the owner: how to sign in here, registering, and trading codes for tokens. */
export function oauthRoutes(context: Context): Router {
  const router = Router();
  const { agents } = context.auth;

  const resource = () => ({
    resource: mcpUrl(context),
    authorization_servers: [context.config.origin],
    scopes_supported: Object.values(SCOPES),
    bearer_methods_supported: ['header'],
    resource_name: 'My Expenses',
  });
  const server = ({ origin }: { readonly origin: string }) => ({
    issuer: origin,
    authorization_endpoint: `${origin}/oauth/authorize`,
    token_endpoint: `${origin}/oauth/token`,
    registration_endpoint: `${origin}/oauth/register`,
    revocation_endpoint: `${origin}/oauth/revoke`,
    response_types_supported: ['code'],
    response_modes_supported: ['query'],
    grant_types_supported: ['authorization_code', 'refresh_token'],
    code_challenge_methods_supported: ['S256'],
    token_endpoint_auth_methods_supported: ['none'],
    revocation_endpoint_auth_methods_supported: ['none'],
    scopes_supported: Object.values(SCOPES),
    authorization_response_iss_parameter_supported: true,
  });
  for (const path of ['/.well-known/oauth-protected-resource', '/.well-known/oauth-protected-resource/mcp'])
    router.get(path, (_req, res) => void res.json(resource()));
  router.get('/.well-known/oauth-authorization-server', (_req, res) => void res.json(server(context.config)));

  const refuse = (res: Response, error: string, description: string, status = 400): void =>
    void res.status(status).json({ error, error_description: description });

  router.post('/oauth/register', limited(20), json({ limit: '20kb' }), (req, res) => {
    const body = registration.safeParse(req.body);
    if (!body.success)
      return refuse(res, 'invalid_redirect_uri', 'Send redirect_uris: https addresses, or http ones on this computer');
    const client = agents.register(body.data.client_name ?? '', body.data.redirect_uris);
    if (!client) return refuse(res, 'temporarily_unavailable', 'Too many programs registered. Try again tomorrow.', 503);
    res.status(201).json({
      client_id: client.id,
      client_id_issued_at: Math.floor(Date.now() / 1000),
      client_name: client.name,
      redirect_uris: client.redirects,
      grant_types: ['authorization_code', 'refresh_token'],
      response_types: ['code'],
      token_endpoint_auth_method: 'none',
      scope: ALL_SCOPES,
    });
  });

  const body = urlencoded({ extended: false, limit: '20kb' });
  router.post('/oauth/token', limited(60), body, (req, res) => {
    const fields = Fields.fromBody(req.body);
    const clientId = fields.text('client_id');
    const asked = fields.optional('resource');
    if (asked !== null && !isThis(context, asked)) return refuse(res, 'invalid_target', 'That is not an address of this server');
    let tokens = null;
    switch (fields.text('grant_type')) {
      case 'authorization_code':
        tokens = agents.redeem(fields.text('code'), clientId, fields.text('redirect_uri'), fields.text('code_verifier'));
        break;
      case 'refresh_token':
        tokens = agents.refresh(fields.text('refresh_token'), clientId);
        break;
      default:
        return refuse(res, 'unsupported_grant_type', 'Use authorization_code or refresh_token');
    }
    if (!tokens) return refuse(res, 'invalid_grant', 'Sign in again');
    res.json({
      access_token: tokens.access,
      token_type: 'Bearer',
      expires_in: tokens.seconds,
      refresh_token: tokens.refresh,
      scope: tokens.scope,
    });
  });

  router.post('/oauth/revoke', limited(60), body, (req, res) => {
    agents.revoke(Fields.fromBody(req.body).text('token'));
    res.status(200).end();
  });
  return router;
}

const isThis = (context: Context, resource: string): boolean => resource.replace(/\/$/, '') === mcpUrl(context);

interface Asked {
  readonly client: Client;
  readonly redirect: string;
  readonly state: string;
  readonly challenge: string;
  readonly readOnly: boolean;
}

/** The page on which the owner, who is signed in, lets an agent in. */
export function consentRoutes(web: Web, router: Router): void {
  const { context } = web;
  const { agents } = context.auth;

  /** An unknown program or address gets no redirect: it could lead anywhere. */
  const known = (value: (name: string) => string): { readonly client: Client; readonly redirect: string } => {
    const client = agents.client(value('client_id'));
    const redirect = value('redirect_uri');
    if (!client || !agents.accepts(client, redirect))
      throw new HttpError(400, 'This request to connect is not valid. Start again from the AI agent.');
    return { client, redirect };
  };
  const back = (redirect: string, answer: Readonly<Record<string, string>>): string => {
    const url = new URL(redirect);
    for (const [name, text] of Object.entries({ ...answer, iss: context.config.origin }))
      if (text !== '') url.searchParams.set(name, text);
    return url.href;
  };

  const page = (req: Request, asked: Asked) => {
    const v = Fields.from({ access: asked.readOnly ? 'read' : 'write' });
    const { host, hostname } = new URL(asked.redirect);
    const local = ['localhost', '127.0.0.1', '[::1]'].includes(hostname);
    return barePage(
      web.assets,
      `Connect ${asked.client.name}?`,
      `It will use your ledger at ${new URL(context.config.origin).host} without asking for your password.`,
      html`${ui.banner(
        local
          ? 'It runs on the computer that you are using now.'
          : html`It returns to <b>${host}</b>. Allow this only if you started it there.`,
      )}
<form method="post" action="/oauth/authorize" class="stack"><input type="hidden" name="_csrf" value="${web.session(req).csrf}">
${ui.hidden('client_id', asked.client.id)}${ui.hidden('redirect_uri', asked.redirect)}${ui.hidden('state', asked.state)}${ui.hidden('code_challenge', asked.challenge)}
${ui.chips(v, 'access', 'It may', [
  ['write', 'Read and change everything'],
  ['read', 'Only read'],
])}
<p class="note">You can disconnect it at any time under More → AI agents, and undo each file that it imports.</p>
${ui.actions(html`<button class="button text" name="answer" value="no">Cancel</button>`, html`<button class="button" name="answer" value="yes">Allow</button>`)}</form>`,
    );
  };

  router.get('/oauth/authorize', (req, res) => {
    const value = (name: string): string => query(req, name);
    const { client, redirect } = known(value);
    const state = value('state');
    const asked = value('resource');
    const wrong =
      value('response_type') !== 'code'
        ? 'unsupported_response_type'
        : value('code_challenge_method') !== 'S256' || !/^[\w-]{43}$/.test(value('code_challenge'))
          ? 'invalid_request'
          : asked !== '' && !isThis(context, asked)
            ? 'invalid_target'
            : null;
    if (wrong) return res.redirect(303, back(redirect, { error: wrong, state }));
    // The answer is a form whose redirect leaves this site, which the page must allow by name.
    const policy = String(res.getHeader('Content-Security-Policy') ?? '');
    res.set('Content-Security-Policy', policy.replace("form-action 'self'", `form-action 'self' ${new URL(redirect).origin}`));
    const readOnly = value('scope') === SCOPES.read;
    return res.type('html').send(page(req, { client, redirect, state, challenge: value('code_challenge'), readOnly }).value);
  });

  web.post(router, '/oauth/authorize', (fields) => {
    const { client, redirect } = known((name) => fields.text(name));
    const state = fields.text('state');
    if (fields.text('answer') !== 'yes') return { to: back(redirect, { error: 'access_denied', state }) };
    const code = agents.allow({
      clientId: client.id,
      redirect,
      challenge: fields.text('code_challenge'),
      scope: fields.text('access') === 'read' ? SCOPES.read : ALL_SCOPES,
    });
    return { to: back(redirect, { code, state }) };
  });
}
