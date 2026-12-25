import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import express, { type ErrorRequestHandler, type Express, urlencoded } from 'express';
import helmet from 'helmet';
import { oauthRoutes } from './agent/oauth.js';
import { agentRoutes } from './agent/routes.js';
import { authRoutes, loginLimit } from './auth/routes.js';
import type { Context } from './context.js';
import { LedgerError } from './ledger/core.js';
import { pages } from './routes/index.js';
import { syncRoutes } from './sync/routes.js';
import { html } from './views/html.js';
import { type Assets, barePage } from './views/layout.js';
import { banner, buttonLink } from './views/ui.js';
import { HttpError, Web } from './web/http.js';

const MANIFEST = JSON.stringify({
  name: 'My Expenses',
  short_name: 'Expenses',
  start_url: '/',
  display: 'standalone',
  background_color: '#141318',
  theme_color: '#141318',
  icons: [{ src: '/icon.svg', sizes: 'any', type: 'image/svg+xml', purpose: 'any' }],
});

export function createApp(context: Context): Express {
  const app = express();
  const { config } = context;
  app.disable('x-powered-by');
  app.set('trust proxy', 1); // Caddy is the only thing in front, and passes on the visitor's address.
  app.set('etag', false);
  app.set('query parser', 'simple');

  app.use(
    helmet({
      contentSecurityPolicy: {
        useDefaults: false,
        directives: {
          defaultSrc: ["'none'"],
          styleSrc: ["'self'"],
          scriptSrc: ["'self'"],
          imgSrc: ["'self'", 'blob:'],
          connectSrc: ["'self'"],
          manifestSrc: ["'self'"],
          formAction: ["'self'"],
          baseUri: ["'none'"],
          frameAncestors: ["'none'"],
        },
      },
      strictTransportSecurity: config.secure ? { maxAge: 31_536_000 } : false,
      referrerPolicy: { policy: 'same-origin' },
      frameguard: { action: 'deny' },
    }),
  );

  const files = join(import.meta.dirname, 'public');
  const assets: Assets = { css: '', js: '' };
  for (const [key, name, type] of [
    ['css', 'app.css', 'text/css'],
    ['js', 'app.js', 'text/javascript'],
  ] as const) {
    const content = readFileSync(join(files, name));
    const path = `/assets/${createHash('sha256').update(content).digest('hex').slice(0, 12)}-${name}`;
    Object.assign(assets, { [key]: path });
    app.get(path, (_req, res) => {
      res.set('Cache-Control', 'public, max-age=31536000, immutable').type(type).send(content);
    });
  }
  const icon = readFileSync(join(files, 'icon.svg'));
  app.get('/icon.svg', (_req, res) => {
    res.set('Cache-Control', 'public, max-age=86400').type('image/svg+xml').send(icon);
  });
  app.get('/manifest.webmanifest', (_req, res) => {
    res.set('Cache-Control', 'public, max-age=86400').type('application/manifest+json').send(MANIFEST);
  });
  app.get('/healthz', (_req, res) => {
    res.type('text').send(context.sql.one('SELECT 1') ? 'ok' : 'fail');
  });

  // Nothing below may be stored by a browser or proxy: it is private.
  app.use((_req, res, next) => {
    res.set('Cache-Control', 'no-store');
    next();
  });

  const web = new Web(context, assets);
  const limit = loginLimit();
  app.use('/api', syncRoutes(context, limit)); // Phones sign in with a token and send no cookies.
  // AI agents. Like phones they bring a token, and never a cookie.
  app.use(oauthRoutes(context));
  app.use('/mcp', agentRoutes(context, context.importer));
  app.use(web.sameOrigin);
  app.use(authRoutes(web, limit));
  app.use(web.requireLogin, urlencoded({ extended: false, limit: '1mb', parameterLimit: 2000 }), pages(web));

  app.use(() => {
    throw new HttpError(404, 'That page does not exist.');
  });
  const onError: ErrorRequestHandler = (error: unknown, req, res, next) => {
    if (res.headersSent) return next(error);
    const known = error instanceof HttpError ? error.status : error instanceof LedgerError ? 422 : clientStatus(error);
    const message =
      error instanceof HttpError || error instanceof LedgerError
        ? error.message
        : known !== null
          ? 'That request could not be read.'
          : 'Something went wrong. Nothing was saved.';
    if (known === null) console.error(`${req.method} ${req.path}`, error);
    res.status(known ?? 500);
    if (/^\/(api|mcp|oauth\/(token|register|revoke))\b/.test(req.path)) return res.json({ error: message });
    return res
      .type('html')
      .send(
        barePage(
          assets,
          known === 404 ? 'Not found' : 'Could not do that',
          null,
          html`${banner(message, 'error')}${buttonLink('/', 'Go to Home', 'plain')}`,
        ).value,
      );
  };
  app.use(onError);
  return app;
}

/** Express reports a malformed or oversized request with its own status. */
function clientStatus(error: unknown): number | null {
  const status = typeof error === 'object' && error !== null && 'status' in error ? error.status : null;
  return typeof status === 'number' && status >= 400 && status < 500 ? status : null;
}
