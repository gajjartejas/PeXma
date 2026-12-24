import { rm } from 'node:fs/promises';
import type { Request, RequestHandler, Response, Router } from 'express';
import multer from 'multer';
import { SESSION_DAYS, type Session, sameSecret } from '../auth/store.js';
import type { Context } from '../context.js';
import { LedgerError } from '../ledger/core.js';
import { type Filter, QUICK, type Quick } from '../reporting/engine.js';
import { type DateRange, isDate, localDate, monthOf, now } from '../time.js';
import type { Html } from '../views/html.js';
import type { Assets, View } from '../views/layout.js';
import { Fields } from './fields.js';

export class HttpError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}
export const notFound = (what = 'That page'): never => {
  throw new HttpError(404, `${what} does not exist. It may have been removed.`);
};

export function cookie(req: Request, name: string): string | undefined {
  for (const part of (req.headers.cookie ?? '').split(';')) {
    const [key, ...value] = part.trim().split('=');
    if (key === name) {
      try {
        return decodeURIComponent(value.join('='));
      } catch {
        return undefined;
      }
    }
  }
  return undefined;
}

export type Upload = Express.Multer.File;

/** Ties requests to the signed-in session and to the forms this server sent out. */
export class Web {
  private readonly sessions = new WeakMap<Request, Session>();
  private readonly upload: RequestHandler;

  constructor(
    readonly context: Context,
    readonly assets: Assets,
  ) {
    this.upload = multer({
      dest: context.paths.temp,
      defParamCharset: 'utf8',
      limits: { fileSize: context.config.maxUploadBytes, files: 10, fields: 500, fieldSize: 100_000 },
    }).any();
  }

  /** The __Host- prefix makes browsers refuse the cookie unless it is secure and set by this exact host. */
  private get sessionCookie(): string {
    return this.context.config.secure ? '__Host-session' : 'session';
  }

  setCookie(res: Response, name: string, value: string, days: number | null, httpOnly = true): void {
    res.cookie(name, value, {
      httpOnly,
      secure: this.context.config.secure,
      sameSite: 'lax',
      path: '/',
      ...(days !== null && { maxAge: days * 86_400_000 }),
    });
  }

  signIn(res: Response): void {
    this.setCookie(res, this.sessionCookie, this.context.auth.createSession().token, SESSION_DAYS);
  }

  signOut(req: Request, res: Response): void {
    this.context.auth.endSession(this.session(req).id);
    res.clearCookie(this.sessionCookie, { path: '/', secure: this.context.config.secure });
  }

  session(req: Request): Session {
    return this.sessions.get(req) ?? notFound();
  }

  readonly requireLogin: RequestHandler = (req, res, next) => {
    const token = cookie(req, this.sessionCookie);
    const session = token === undefined ? undefined : this.context.auth.session(token);
    if (!session) {
      res.redirect(
        303,
        this.context.auth.hasPassword()
          ? `/login${req.method === 'GET' && req.path !== '/' ? `?next=${encodeURIComponent(req.originalUrl)}` : ''}`
          : '/setup',
      );
      return;
    }
    this.sessions.set(req, session);
    next();
  };

  /** Changes are accepted only from this site's own pages: browsers name the page's origin on every POST. */
  readonly sameOrigin: RequestHandler = (req, _res, next) => {
    if (req.method === 'GET' || req.method === 'HEAD') return next();
    const { origin } = req.headers;
    const site = req.headers['sec-fetch-site'];
    if (origin === undefined ? site === 'cross-site' : origin !== this.context.config.origin)
      throw new HttpError(403, 'This request came from another site.');
    next();
  };

  view(req: Request, res: Response): View {
    const flash = cookie(req, 'flash') ?? null;
    if (flash !== null) res.clearCookie('flash', { path: '/' });
    const theme = cookie(req, 'theme');
    const engine = this.context.engine();
    const today = localDate(now(), engine.zone);
    return {
      engine,
      csrf: this.session(req).csrf,
      theme: theme === 'light' || theme === 'dark' ? theme : 'system',
      flash,
      assets: this.assets,
      today,
      range: readRange(cookie(req, 'range')) ?? monthOf(today),
      filter: readFilter(cookie(req, 'filter')),
    };
  }

  /** Remembers the range or filters for this browser, until it closes. */
  remember(res: Response, change: { readonly range?: DateRange; readonly filter?: Filter }): void {
    if (change.range) this.setCookie(res, 'range', `${change.range.from}..${change.range.to}`, null);
    if (change.filter) this.setCookie(res, 'filter', writeFilter(change.filter), null);
  }

  /** Registers a page. */
  get(router: Router, path: string, render: (view: View, req: Request, res: Response) => Html): void {
    router.get(path, (req, res) => {
      res.type('html').send(render(this.view(req, res), req, res).value);
    });
  }

  private async read(req: Request, res: Response): Promise<{ fields: Fields; files: readonly Upload[] }> {
    if (req.is('multipart/form-data')) {
      await new Promise<void>((resolve, reject) =>
        this.upload(req, res, (error: unknown) =>
          error ? reject(uploadError(error, this.context.config.maxUploadBytes)) : resolve(),
        ),
      );
    }
    const files = Array.isArray(req.files) ? req.files : [];
    const fields = Fields.fromBody(req.body);
    if (!sameSecret(fields.text('_csrf'), this.session(req).csrf)) {
      await discard(files);
      throw new HttpError(403, 'This form is out of date. Go back, reload the page and try again.');
    }
    return { fields, files };
  }

  /** Registers a one-button action that saves and returns to a page. */
  post(
    router: Router,
    path: string,
    action: (fields: Fields, req: Request, res: Response) => { readonly to: string; readonly flash?: string },
  ): void {
    router.post(path, async (req, res) => {
      const { fields, files } = await this.read(req, res);
      await discard(files);
      this.done(res, action(fields, req, res));
    });
  }

  private done(res: Response, result: { readonly to: string; readonly flash?: string }): void {
    if (result.flash) this.setCookie(res, 'flash', result.flash, null);
    res.redirect(303, result.to);
  }

  /**
   * Registers a form at one address: GET shows it, POST saves it. A refused form comes back with what was typed. A
   * button named "action" asks only for a redraw, for example with one more line.
   */
  form<Model>(
    router: Router,
    path: string,
    form: {
      /** Records the form is about; may answer 404. */
      readonly load: (req: Request) => Model;
      readonly initial: (model: Model, req: Request) => Fields;
      readonly render: (view: View, model: Model, values: Fields, req: Request) => Html;
      readonly redraw?: (model: Model, values: Fields, action: string) => Fields;
      readonly save: (
        model: Model,
        fields: Fields,
        req: Request,
        files: readonly Upload[],
      ) => { readonly to: string; readonly flash?: string } | Promise<{ readonly to: string; readonly flash?: string }>;
    },
  ): void {
    this.get(router, path, (view, req) => {
      const model = form.load(req);
      return form.render(view, model, form.initial(model, req), req);
    });
    router.post(path, async (req, res) => {
      const { fields, files } = await this.read(req, res);
      try {
        const model = form.load(req);
        const action = fields.text('action');
        const send = (values: Fields, status: number): void => {
          res
            .status(status)
            .type('html')
            .send(form.render(this.view(req, res), model, values, req).value);
        };
        if (action !== '') {
          send(form.redraw?.(model, fields, action) ?? fields, 200);
          return;
        }
        try {
          this.done(res, await form.save(model, fields, req, files));
        } catch (error) {
          if (!(error instanceof LedgerError)) throw error;
          send(fields.withError(error), 422);
        }
      } finally {
        await discard(files);
      }
    });
  }
}

/** Removes uploads still in the temporary folder. Files that were kept have already been moved. */
export async function discard(files: readonly Upload[]): Promise<void> {
  await Promise.all(files.map((file) => rm(file.path, { force: true })));
}

function uploadError(error: unknown, limit: number): unknown {
  if (!(error instanceof multer.MulterError)) return error;
  return new HttpError(
    413,
    error.code === 'LIMIT_FILE_SIZE'
      ? `That file is too large. This server accepts files up to ${limit / 1024 / 1024} MB.`
      : 'That upload could not be read.',
  );
}

export const param = (req: Request, name: string): string => {
  const value = req.params[name];
  return typeof value === 'string' ? value : notFound();
};
export const query = (req: Request, name: string): string => {
  const value = req.query[name];
  return typeof value === 'string' ? value : '';
};

/** Only paths on this site, so a link cannot send someone elsewhere after signing in. */
export const localPath = (path: string, fallback = '/'): string => (/^\/(?![/\\])[^\\\s\p{Cc}]*$/u.test(path) ? path : fallback);

function readRange(text: string | undefined): DateRange | null {
  const [from = '', to = ''] = (text ?? '').split('..');
  return isDate(from) && isDate(to) && from <= to ? { from, to } : null;
}

const writeFilter = (filter: Filter): string =>
  [filter.quick, ...[filter.categories, filter.accounts, filter.methods].map((ids) => [...ids].slice(0, 25).join('.'))].join('|');

function readFilter(text: string | undefined): Filter {
  const [quick = 'all', ...sets] = (text ?? '').split('|');
  const [categories, accounts, methods] = [0, 1, 2].map((index) => new Set((sets[index] ?? '').split('.').filter(Boolean)));
  return {
    quick: Object.hasOwn(QUICK, quick) ? (quick as Quick) : 'all',
    categories: categories ?? new Set(),
    accounts: accounts ?? new Set(),
    methods: methods ?? new Set(),
  };
}
