import { Router, urlencoded } from 'express';
import { rateLimit } from 'express-rate-limit';
import { html } from '../views/html.js';
import { barePage } from '../views/layout.js';
import { banner, field, submit } from '../views/ui.js';
import { FieldError, Fields } from '../web/fields.js';
import { HttpError, localPath, query, type Web } from '../web/http.js';
import { MIN_PASSWORD } from './store.js';

/** Wrong passwords are limited per address, for the web page and phone sign-in together. */
export const loginLimit = () =>
  rateLimit({
    windowMs: 15 * 60_000,
    limit: 10,
    skipSuccessfulRequests: true,
    requestWasSuccessful: (_req, res) => res.statusCode < 400,
    standardHeaders: 'draft-8',
    legacyHeaders: false,
    message: 'Too many attempts. Wait 15 minutes and try again.',
  });

export function newPassword(fields: Fields): string {
  const password = fields.all('password')[0] ?? '';
  if (password.length < MIN_PASSWORD) throw new FieldError('password', `Use at least ${MIN_PASSWORD} characters`);
  if (password.length > 200) throw new FieldError('password', 'Use at most 200 characters');
  if (password !== (fields.all('repeat')[0] ?? '')) throw new FieldError('repeat', 'The passwords do not match');
  return password;
}

/** Signing in, and setting the first password on a new server. */
export function authRoutes(web: Web, limit: ReturnType<typeof loginLimit>): Router {
  const router = Router();
  const { auth } = web.context;
  const body = urlencoded({ extended: false, limit: '20kb' });

  const setup = (values: Fields) =>
    barePage(
      web.assets,
      'Set up your ledger',
      'This server has no password yet.',
      html`
${banner('The setup code is in the server log. It proves that you run this server.')}
${values.error && !values.error.field && banner(values.error.message, 'error')}
<form method="post" action="/setup" class="stack">${field(values, 'code', 'Setup code', { required: true, extra: { autocomplete: 'off', autocapitalize: 'characters' } })}
${field(values, 'password', 'Password', { type: 'password', required: true, hint: `At least ${MIN_PASSWORD} characters. It protects all your financial data.`, extra: { autocomplete: 'new-password' } })}
${field(values, 'repeat', 'Repeat password', { type: 'password', required: true, extra: { autocomplete: 'new-password' } })}${submit('Set password')}</form>`,
    );

  const login = (values: Fields) =>
    barePage(
      web.assets,
      'My Expenses',
      'Sign in to see your ledger.',
      html`<form method="post" action="/login" class="stack">
<input type="hidden" name="next" value="${values.text('next')}">${field(values, 'password', 'Password', { type: 'password', required: true, extra: { autocomplete: 'current-password', autofocus: true } })}${submit('Sign in')}</form>`,
    );

  router.get('/setup', (_req, res) => {
    if (auth.hasPassword()) return res.redirect(303, '/login');
    return res.type('html').send(setup(Fields.from({})).value);
  });
  router.post('/setup', limit, body, async (req, res) => {
    if (auth.hasPassword()) return res.redirect(303, '/login');
    const fields = Fields.fromBody(req.body);
    try {
      if (!auth.checkSetupCode(fields.text('code'))) throw new FieldError('code', 'That code is not right');
      await auth.setPassword(newPassword(fields));
    } catch (error) {
      if (!(error instanceof FieldError)) throw error;
      return res
        .status(422)
        .type('html')
        .send(setup(fields.withError(error)).value);
    }
    web.signIn(res);
    return res.redirect(303, '/');
  });

  router.get('/login', (req, res) => {
    if (!auth.hasPassword()) return res.redirect(303, '/setup');
    return res.type('html').send(login(Fields.from({ next: localPath(query(req, 'next')) })).value);
  });
  router.post('/login', limit, body, async (req, res) => {
    const fields = Fields.fromBody(req.body);
    const correct = await auth.checkPassword(fields.all('password')[0] ?? '');
    if (correct === null) throw new HttpError(503, 'The server is busy. Try again in a minute.');
    if (!correct) {
      return res
        .status(401)
        .type('html')
        .send(login(fields.withError(new FieldError('password', 'That password is not right'))).value);
    }
    web.signIn(res);
    return res.redirect(303, localPath(fields.text('next')));
  });
  return router;
}
