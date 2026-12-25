import { createWriteStream } from 'node:fs';
import { rm, stat } from 'node:fs/promises';
import { join } from 'node:path';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import type { ReadableStream } from 'node:stream/web';
import { createMcpHandler } from '@modelcontextprotocol/server';
import { json, type Request, type RequestHandler, Router } from 'express';
import { z } from 'zod';
import type { Context } from '../context.js';
import { DOCUMENT_TAG, isTag } from '../db/model.js';
import { LedgerError, newId } from '../ledger/core.js';
import { sizeLimit } from '../sync/routes.js';
import { HttpError, param, query } from '../web/http.js';
import { type Agent, ALL_SCOPES, SCOPES } from './access.js';
import { DocumentStore } from './documents.js';
import type { Importer } from './importer.js';
import { mcpUrl, metadataUrl } from './oauth.js';
import { importSchema } from './rows.js';
import { mcpServer } from './tools.js';
import { documentView } from './views.js';

export const filesBody = z.object({
  files: z
    .array(
      z.object({
        sha256: z.string().regex(/^[0-9a-f]{64}$/, 'Send the SHA-256 as 64 lowercase hexadecimal digits'),
        name: z.string().min(1).max(500),
        size: z.number().int().min(0).optional(),
      }),
    )
    .max(5000),
});

/** An answer that is a file. */
class Stored {
  constructor(
    readonly path: string,
    readonly name: string,
  ) {}
}

/** The messages of an event stream that has ended. */
const eventsIn = (stream: string): unknown[] =>
  stream
    .split('\n')
    .filter((line) => line.startsWith('data:') && line.length > 6)
    .map((line) => JSON.parse(line.slice(5)) as unknown);

/** What AI agents reach: the MCP server, and the addresses that their scripts send files to. */
export function agentRoutes(context: Context, importer: Importer): Router {
  const router = Router();
  const { agents } = context.auth;
  const signedIn = new WeakMap<Request, Agent>();
  const documents = new DocumentStore(context, importer);

  const allow =
    (kind: 'access' | 'upload'): RequestHandler =>
    (req, res, next) => {
      const token = /^Bearer ([\w-]{20,100})$/i.exec(req.headers.authorization ?? '')?.[1];
      const agent = token === undefined ? undefined : agents.agent(token, kind);
      // Agents send no Origin. A page of another site does, and has no business here.
      const { origin } = req.headers;
      if (origin !== undefined && origin !== context.config.origin)
        throw new HttpError(403, 'This request came from another site.');
      if (agent && (kind === 'access' || agent.scope.includes(SCOPES.write))) {
        signedIn.set(req, agent);
        next();
        return;
      }
      if (kind === 'access')
        res.set(
          'WWW-Authenticate',
          `Bearer ${token === undefined ? '' : 'error="invalid_token", '}resource_metadata="${metadataUrl(context)}", scope="${ALL_SCOPES}"`,
        );
      res
        .status(401)
        .json({ error: kind === 'access' ? 'Sign in first' : 'This token has ended. Ask for another with get_upload_access.' });
    };
  const agentOf = (req: Request): Agent => signedIn.get(req) as Agent;

  // The MCP server -------------------------------------------------------------------------------------------------------------

  const handler = createMcpHandler((request) => mcpServer(context, importer, request.authInfo?.extra?.['agent'] as Agent), {
    onerror: (error) => console.error('MCP', error.message),
  });
  router.all('/', allow('access'), json({ limit: '4mb' }), async (req, res) => {
    const agent = agentOf(req);
    const stop = new AbortController();
    res.on('close', () => stop.abort());
    const headers = new Headers();
    for (const [name, value] of Object.entries(req.headers)) if (typeof value === 'string') headers.set(name, value);
    // Tools such as Swagger, Postman and curl ask for plain JSON, which the protocol's own answers are not.
    const plain = req.method === 'POST' && !(req.headers.accept ?? '').includes('text/event-stream');
    if (plain) headers.set('accept', 'application/json, text/event-stream');
    const request = new globalThis.Request(mcpUrl(context), {
      method: req.method,
      headers,
      signal: stop.signal,
      ...(req.method === 'POST' && { body: JSON.stringify(req.body) }),
    });
    const answer = await handler.fetch(request, {
      parsedBody: req.method === 'POST' ? req.body : undefined,
      authInfo: { token: agent.id, clientId: agent.id, scopes: agent.scope.split(' '), extra: { agent } },
    });
    if (plain && answer.headers.get('content-type')?.startsWith('text/event-stream')) {
      const messages = eventsIn(await answer.text());
      res.json(Array.isArray(req.body) ? messages : (messages.at(-1) ?? null));
      return;
    }
    res.status(answer.status);
    answer.headers.forEach((value, name) => void res.setHeader(name, value));
    if (!answer.body) {
      res.end();
      return;
    }
    await pipeline(Readable.fromWeb(answer.body as ReadableStream), res).catch((error: unknown) => {
      if (!stop.signal.aborted) throw error;
    });
  });

  // For scripts ------------------------------------------------------------------------------------------------------------------

  const read = <T>(schema: z.ZodType<T>, body: unknown): T => {
    const parsed = schema.safeParse(body);
    if (parsed.success) return parsed.data;
    const wrong = parsed.error.issues.slice(0, 10).map((issue) => `${issue.path.join('.')}: ${issue.message}`);
    throw new HttpError(400, wrong.join('; '));
  };
  /** Scripts get the reason of a refusal as JSON. */
  const answer =
    (run: (req: Request) => unknown): RequestHandler =>
    async (req, res) => {
      try {
        const result = await run(req);
        if (result instanceof Stored) {
          res.set({
            'Content-Type': 'application/octet-stream',
            'Content-Disposition': `attachment; filename*=UTF-8''${encodeURIComponent(result.name)}`,
          });
          res.sendFile(result.path);
        } else res.json(result);
      } catch (error) {
        if (error instanceof LedgerError) res.status(422).json({ error: error.message });
        else if (error instanceof HttpError) res.status(error.status).json({ error: error.message });
        else throw error;
      }
    };

  router.post(
    '/files',
    allow('upload'),
    json({ limit: '4mb' }),
    answer((req) => {
      const { files } = read(filesBody, req.body);
      const byStatus: Record<string, string[]> = {};
      context.imports.sql.write(() => {
        for (const { sha256, name, size } of files) {
          const file =
            context.imports.bySha(sha256) ??
            context.imports.remember(sha256, { name, agent: agentOf(req).name, ...(size !== undefined && { size }) });
          const list = byStatus[file.status] ?? [];
          list.push(name);
          byStatus[file.status] = list;
        }
      });
      return byStatus;
    }),
  );

  router.post(
    '/import',
    allow('upload'),
    json({ limit: '20mb' }),
    answer((req) => importer.import(read(importSchema, req.body), agentOf(req).name)),
  );

  router.put(
    '/documents',
    allow('upload'),
    answer(async (req) => {
      const name = query(req, 'name') || 'document';
      const tag = query(req, 'tag') || null;
      if (tag !== null && !isTag(tag)) throw new HttpError(400, `tag is one of ${Object.keys(DOCUMENT_TAG).join(', ')}`);
      const kind = (['transaction', 'item', 'account'] as const).find((one) => query(req, one) !== '');
      const expected = query(req, 'sha256').toLowerCase();
      const path = join(context.paths.temp, newId());
      try {
        await pipeline(req, sizeLimit(context.config.maxUploadBytes), createWriteStream(path, { mode: 0o600 }));
        const { size } = await stat(path);
        if (size === 0) throw new HttpError(400, 'The file is empty. With curl, use --data-binary @file.');
        const row = await documents.add(path, size, name, tag, kind ? { kind, id: query(req, kind) } : null);
        if (expected !== '' && row.checksum !== expected)
          throw new HttpError(422, 'The file arrived with another content than its sha256 says');
        return documentView(row);
      } finally {
        await rm(path, { force: true });
      }
    }),
  );

  router.get(
    '/documents/:id',
    allow('upload'),
    answer((req) => {
      const id = param(req, 'id');
      const row = context.engine().data.attachment.get(id);
      if (!row || !context.files.has(id)) throw new HttpError(404, 'That document is not here');
      return new Stored(context.files.path(id), row.file_name);
    }),
  );
  return router;
}
