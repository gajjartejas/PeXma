import { createWriteStream } from 'node:fs';
import { rm } from 'node:fs/promises';
import { join } from 'node:path';
import { Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { json, type Request, type RequestHandler, Router } from 'express';
import { z } from 'zod';
import type { loginLimit } from '../auth/routes.js';
import type { Device } from '../auth/store.js';
import type { Context } from '../context.js';
import type { AttachmentRow } from '../db/model.js';
import { newId } from '../ledger/core.js';
import { now } from '../time.js';
import { HttpError, param } from '../web/http.js';
import { sha256 } from './files.js';
import { BadChange, type Change, isKind, type Kind, Replica } from './replica.js';

/** Goes up when the records change shape, so that an app and a server of different versions do not mix them up. */
export const PROTOCOL = 3;
const PAGE = 1_000;
const FILES_ASKED = 200;

const value = z.union([z.string(), z.number(), z.null()]);
const row = z.record(z.string(), value);
const instant = z.iso.datetime({ precision: 3 });
const pushBody = z.object({
  changes: z
    .array(
      z.object({
        kind: z
          .string()
          .refine(isKind)
          .transform((text) => text as Kind),
        id: z.string().min(1).max(64),
        changedAt: instant,
        data: z.object({ row, parts: z.record(z.string(), z.array(row)) }).nullable(),
      }),
    )
    .max(2000),
});

/** Asked at the start of a sync. The device uses the clock to correct the times of its changes. */
export interface Status {
  readonly protocol: number;
  readonly clock: string;
  /** The server has fewer changes than the device has read: it was restored from a backup. The device sends everything. */
  readonly reset: boolean;
  /** Larger files are not accepted, so the device keeps them to itself. */
  readonly maxFileBytes: number;
}
/** The server's versions of the records it did not take from the device, because its own are newer. */
export interface PushResult {
  readonly changes: readonly Change[];
}
export interface PullResult {
  readonly changes: readonly Change[];
  readonly cursor: number;
  /** True while there are more changes to fetch with the new cursor. */
  readonly more: boolean;
  /** The latest change here. A device that asks kind by kind is up to date to this point once it has asked for them all. */
  readonly latest: number;
  /** Attachments whose file the server does not have. */
  readonly wantedFiles: readonly string[];
}

export function syncRoutes(context: Context, limit: ReturnType<typeof loginLimit>): Router {
  const router = Router();
  const replica = new Replica(context.sql);
  const devices = new WeakMap<Request, Device>();
  const { auth, files } = context;

  const requireDevice: RequestHandler = (req, _res, next) => {
    const token = /^Bearer ([\w-]{20,100})$/.exec(req.headers.authorization ?? '')?.[1];
    const device = token === undefined ? undefined : auth.device(token);
    if (!device) throw new HttpError(401, 'This device is not signed in');
    devices.set(req, device);
    next();
  };
  const deviceOf = (req: Request): Device =>
    devices.get(req) ??
    (() => {
      throw new HttpError(401, 'This device is not signed in');
    })();

  router.post('/devices', limit, json({ limit: '10kb' }), async (req, res) => {
    const body = z.object({ password: z.string().max(200), name: z.string().max(200) }).safeParse(req.body);
    if (!body.success) throw new HttpError(400, 'Send a password and a device name');
    const correct = await auth.checkPassword(body.data.password);
    if (correct === null) throw new HttpError(503, 'The server is busy. Try again in a minute.');
    if (!correct) throw new HttpError(401, 'That password is not right');
    const { token } = auth.addDevice(body.data.name);
    res.status(201).json({ token, protocol: PROTOCOL });
  });

  router.delete('/devices/current', requireDevice, (req, res) => {
    auth.removeDevice(deviceOf(req).id);
    res.status(204).end();
  });

  const cursorOf = (req: Request): number => {
    const cursor = z.coerce
      .number()
      .int()
      .min(0)
      .safeParse(req.query['after'] ?? '');
    return cursor.success
      ? cursor.data
      : (() => {
          throw new HttpError(400, 'Say after which change');
        })();
  };

  router.get('/status', requireDevice, (req, res) => {
    const body: Status = {
      protocol: PROTOCOL,
      clock: now(),
      reset: cursorOf(req) > replica.latest(),
      maxFileBytes: context.config.maxUploadBytes,
    };
    res.json(body);
  });

  router.post('/changes', requireDevice, json({ limit: '20mb' }), (req, res) => {
    const parsed = pushBody.safeParse(req.body);
    if (!parsed.success) throw new HttpError(400, 'This app version cannot sync with this server. Update both.');
    const device = deviceOf(req);
    const clock = now();
    const refused: Change[] = [];
    try {
      replica.receive(() => {
        for (const change of parsed.data.changes) {
          // A time ahead of the server's would keep winning against later edits.
          const changedAt = change.changedAt > clock ? clock : change.changedAt;
          if (replica.apply({ ...change, changedAt }, device.id)) continue;
          const current = replica.journal(change.kind, change.id);
          const here = current && replica.read(current);
          if (here && !(here.changedAt === changedAt && replica.holds(change, here))) refused.push(here);
        }
      });
    } catch (error) {
      if (error instanceof BadChange) throw new HttpError(400, error.message);
      if (isConstraint(error))
        throw new HttpError(409, 'A change refers to something the server does not have, or breaks a ledger rule');
      throw error;
    }
    const body: PushResult = { changes: refused };
    res.json(body);
  });

  router.get('/changes', requireDevice, (req, res) => {
    const cursor = cursorOf(req);
    const device = deviceOf(req);
    const latest = replica.latest();
    const size = Math.min(PAGE, Math.max(1, Math.trunc(Number(req.query['limit'])) || PAGE));
    const kind = req.query['kind'];
    if (kind !== undefined && !(typeof kind === 'string' && isKind(kind))) throw new HttpError(400, 'Unknown kind of record');
    const page =
      kind === undefined
        ? replica.since(cursor, device.id, size + 1)
        : replica.sinceOfKind(kind, req.query['deleted'] === '1', cursor, device.id, size + 1);
    const send = page.slice(0, size);
    auth.synced(device.id);
    const body: PullResult = {
      changes: send.map((row) => replica.read(row)),
      cursor: send.at(-1)?.seq ?? cursor,
      more: page.length > size,
      latest,
      wantedFiles: kind === undefined && page.length <= size ? context.missingFiles(FILES_ASKED) : [],
    };
    res.json(body);
  });

  router.get('/files/:id', requireDevice, (req, res) => {
    const id = param(req, 'id');
    if (!files.has(id)) throw new HttpError(404, 'The server does not have that file yet');
    res.type('application/octet-stream').sendFile(files.path(id));
  });

  router.put('/files/:id', requireDevice, async (req, res) => {
    const id = param(req, 'id');
    const attachment = context.sql.one<AttachmentRow>('SELECT * FROM attachment WHERE id = ?', id);
    if (!attachment) throw new HttpError(404, 'Send the attachment record before its file');
    if (files.has(id)) {
      res.status(204).end();
      return;
    }
    const temporary = join(context.paths.temp, newId());
    try {
      await pipeline(req, sizeLimit(context.config.maxUploadBytes), createWriteStream(temporary, { mode: 0o600 }));
      if (attachment.checksum !== null && (await sha256(temporary)) !== attachment.checksum)
        throw new HttpError(422, 'The file arrived damaged. Send it again.');
      await files.keep(id, temporary);
      res.status(204).end();
    } finally {
      await rm(temporary, { force: true });
    }
  });
  return router;
}

export function sizeLimit(bytes: number): Transform {
  let size = 0;
  return new Transform({
    transform(chunk: Buffer, _encoding, done) {
      size += chunk.length;
      if (size > bytes) done(new HttpError(413, 'That file is too large'));
      else done(null, chunk);
    },
  });
}

const isConstraint = (error: unknown): boolean =>
  typeof error === 'object' &&
  error !== null &&
  'code' in error &&
  typeof error.code === 'string' &&
  error.code.startsWith('SQLITE_CONSTRAINT');
