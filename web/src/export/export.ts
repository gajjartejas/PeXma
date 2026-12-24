import { createHash } from 'node:crypto';
import { closeSync, createReadStream, openSync, writeSync } from 'node:fs';
import { mkdir, rm, stat, statfs, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { crc32 } from 'node:zlib';
import Database from 'better-sqlite3';
import type { Response } from 'express';
import type { Context } from '../context.js';
import { LedgerError, newId } from '../ledger/core.js';
import { isLive } from '../reporting/engine.js';
import { bounds, type DateRange, localDate, now } from '../time.js';
import { ExportContents } from './contents.js';
import { run, runBeside } from './copy.js';
import { Spreadsheets } from './spreadsheets.js';
import { type ZipEntry, zip } from './zip.js';

/** What manifest.json says about an export. The phone reads it back when it restores one: see ExportManifest.kt. */
export interface Manifest {
  readonly format: 'expenses-export';
  readonly version: 1;
  readonly madeBy: 'web' | 'android';
  readonly createdAt: string;
  /** The version of the database layout. */
  readonly ledgerVersion: number;
  /** Null when the export holds everything. Only then can it be restored. */
  readonly period: DateRange | null;
  readonly timeZone: string;
  readonly currency: string;
  readonly transactions: number;
  readonly database: { readonly path: string; readonly size: number; readonly sha256: string };
  readonly documentsIncluded: boolean;
  readonly documents: readonly { readonly id: string; readonly path: string; readonly size: number; readonly sha256: string }[];
  /** Documents of these records whose file was not on the device that made the export. */
  readonly missingFiles: readonly string[];
}

/** What an export would hold, to show before making it. */
export interface Estimate {
  readonly transactions: number;
  readonly documents: number;
  readonly bytes: number;
}

/** The compressed database and spreadsheets take about this much for each transaction, on top of what is always there. */
const BYTES_PER_TRANSACTION = 700;
const BYTES_ALWAYS = 30_000;

export function estimate(context: Context, period: DateRange | null, withDocuments: boolean): Estimate {
  const engine = context.engine();
  const contents = new ExportContents(engine.data, period, engine.zone);
  const transactions = contents.events.reduce((sum, event) => sum + (isLive(event) ? 1 : 0), 0);
  const documents = withDocuments ? [...contents.documents().keys()].filter((row) => context.files.has(row.id)) : [];
  const bytes = documents.reduce((sum, row) => sum + row.size_bytes, BYTES_ALWAYS + transactions * BYTES_PER_TRANSACTION);
  return { transactions, documents: documents.length, bytes };
}

async function measure(path: string): Promise<{ size: number; crc32: number; sha256: string }> {
  const hash = createHash('sha256');
  let size = 0;
  let checksum = 0;
  for await (const chunk of createReadStream(path, { highWaterMark: 256 * 1024 }) as AsyncIterable<Buffer>) {
    size += chunk.length;
    checksum = crc32(chunk, checksum);
    hash.update(chunk);
  }
  return { size, crc32: checksum, sha256: hash.digest('hex') };
}

/** Writes text in pieces of about a megabyte, after the mark that tells Excel it is UTF-8. */
function writeText(path: string, lines: Iterable<string>): void {
  const file = openSync(path, 'wx', 0o600);
  try {
    let text = '\uFEFF';
    for (const line of lines) {
      text += line;
      if (text.length < 1 << 20) continue;
      writeSync(file, text);
      text = '';
    }
    writeSync(file, text);
  } finally {
    closeSync(file);
  }
}

const seqOf = (db: Database.Database): number =>
  (db.prepare("SELECT seq FROM sqlite_sequence WHERE name = 'sync_change'").get() as { seq: number } | undefined)?.seq ?? 0;

/** Copies the ledger while it is in use, and returns at a moment when the copy holds exactly what the ledger holds. */
async function copyLedger(context: Context, to: string): Promise<void> {
  for (let attempt = 1; ; attempt++) {
    const job = { job: 'copy', from: context.paths.ledger, to } as const;
    // Someone who keeps saving records cannot hold up the export forever: the last attempt makes everyone wait.
    if (attempt < 3) await runBeside(job);
    else run(job);
    const copy = new Database(to, { readonly: true });
    const seq = seqOf(copy);
    copy.close();
    if (seq === seqOf(context.sql.db)) return;
    await rm(to);
  }
}

/** Streams a ZIP with the spreadsheets, documents and database of a period, or of everything when the period is null. */
export async function sendExport(
  context: Context,
  res: Response,
  period: DateRange | null,
  withDocuments: boolean,
): Promise<void> {
  const folder = join(context.paths.temp, `export-${newId()}`);
  await mkdir(folder, { mode: 0o700 });
  try {
    const needed = (await stat(context.paths.ledger)).size * 3;
    const disk = await statfs(folder);
    if (disk.bavail * disk.bsize < needed)
      throw new LedgerError('The server does not have enough free space to make this export.');

    const copy = join(folder, 'copy.db');
    await copyLedger(context, copy);
    // Nothing may be awaited until the spreadsheets are written, so that they show the same moment as the copy.
    const engine = context.engine();
    const contents = new ExportContents(engine.data, period, engine.zone);
    const listed = withDocuments ? contents.documents() : new Map<never, never>();
    const missing = [...listed.keys()].filter((row) => !context.files.has(row.id));
    for (const row of missing) listed.delete(row);
    const sheets = new Spreadsheets(engine, contents, listed).files();
    for (const [name, lines] of Object.entries(sheets)) writeText(join(folder, name), lines);

    const database = join(folder, 'ledger.db');
    const script = join(context.config.migrationsDir, period ? 'export-period.sql' : 'export-whole.sql');
    await runBeside({ job: 'prepare', from: copy, to: database, script, period: period && bounds(period, engine.zone) });
    await rm(copy);

    const file = async (name: string, path: string, compress: boolean): Promise<ZipEntry & { readonly sha256: string }> => ({
      name,
      path,
      compress,
      ...(await measure(path)),
    });
    const ledger = await file('ledger.db', database, true);
    const texts = [];
    for (const name of Object.keys(sheets)) texts.push(await file(name, join(folder, name), true));
    const documents = [];
    for (const [row, path] of listed) documents.push({ id: row.id, ...(await file(path, context.files.path(row.id), false)) });

    const at = new Date();
    const manifest: Manifest = {
      format: 'expenses-export',
      version: 1,
      madeBy: 'web',
      createdAt: at.toISOString(),
      ledgerVersion: context.sql.db.pragma('user_version', { simple: true }) as number,
      period,
      timeZone: engine.zone,
      currency: engine.currency,
      transactions: contents.events.filter(isLive).length,
      database: { path: ledger.name, size: ledger.size, sha256: ledger.sha256 },
      documentsIncluded: withDocuments,
      documents: documents.map(({ id, name, size, sha256 }) => ({ id, path: name, size, sha256 })),
      missingFiles: missing.map((row) => row.id),
    };
    const about = join(folder, 'manifest.json');
    await writeFile(about, JSON.stringify(manifest, null, 1), { mode: 0o600 });
    // The manifest and the database come first, so that a restore can refuse early.
    const entries = [await file('manifest.json', about, true), ledger, ...texts, ...documents];

    const what = period ? `${period.from}-to-${period.to}` : `everything-${localDate(now(), engine.zone)}`;
    res.set({ 'Content-Type': 'application/zip', 'Content-Disposition': `attachment; filename="expenses-${what}.zip"` });
    await pipeline(Readable.from(zip(entries, at)), res);
  } finally {
    await rm(folder, { force: true, recursive: true });
  }
}
