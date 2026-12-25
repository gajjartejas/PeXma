import { createReadStream } from 'node:fs';
import { readdir, rename, rm, stat } from 'node:fs/promises';
import { join } from 'node:path';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { createGzip } from 'node:zlib';
import type { Response } from 'express';
import type { Context } from './context.js';
import { newId } from './ledger/core.js';
import { now } from './time.js';

const HOUR = 3_600_000;

/** Copies the ledger while it is in use, then removes the oldest copies beyond the number kept. */
export async function backUp(context: Context): Promise<string> {
  const { backups } = context.paths;
  const file = join(backups, `ledger-${now().slice(0, 10)}.db`);
  // Written beside the final name first, so an interrupted copy never looks like a good backup.
  await rm(`${file}.part`, { force: true });
  await context.sql.db.backup(`${file}.part`);
  await rename(`${file}.part`, file);
  await context.imports.sql.db.backup(join(backups, `imports-${now().slice(0, 10)}.db`));
  for (const kind of ['ledger', 'imports']) {
    const kept = (await readdir(backups)).filter((name) => new RegExp(`^${kind}-\\d{4}-\\d{2}-\\d{2}\\.db$`).test(name)).sort();
    await Promise.all(kept.slice(0, -context.config.backupsKept).map((name) => rm(join(backups, name))));
  }
  return file;
}

/** One backup a day, checked hourly so a restart does not skip it. */
export function startBackups(context: Context): () => void {
  const check = async (): Promise<void> => {
    const today = join(context.paths.backups, `ledger-${now().slice(0, 10)}.db`);
    if (!(await stat(today).catch(() => null))) await backUp(context);
  };
  const run = (): void => void check().catch((error: unknown) => console.error('Backup failed', error));
  run();
  const timer = setInterval(run, HOUR);
  return () => clearInterval(timer);
}

const BLOCK = 512;
const padding = (size: number): Buffer => Buffer.alloc((BLOCK - (size % BLOCK)) % BLOCK);

/** The header of one file in a tar archive (the POSIX "ustar" layout). */
function tarHeader(name: string, size: number): Buffer {
  const header = Buffer.alloc(BLOCK);
  const octal = (value: number, length: number): string => `${value.toString(8).padStart(length - 1, '0')}\0`;
  header.write(name, 0, 100);
  header.write(octal(0o600, 8), 100);
  header.write(octal(0, 8), 108);
  header.write(octal(0, 8), 116);
  header.write(octal(size, 12), 124);
  header.write(octal(Math.floor(Date.now() / 1000), 12), 136);
  header.write('        ', 148);
  header.write('0', 156);
  header.write('ustar\x0000', 257);
  header.write(
    `${header
      .reduce((sum, byte) => sum + byte, 0)
      .toString(8)
      .padStart(6, '0')}\0 `,
    148,
  );
  return header;
}

/** Streams a .tar.gz with a fresh copy of the ledger and every attachment. The sign-in database is left out. */
export async function sendBackup(context: Context, res: Response): Promise<void> {
  const copy = join(context.paths.temp, `${newId()}.db`);
  const imports = `${copy}.imports`;
  try {
    await context.sql.db.backup(copy);
    await context.imports.sql.db.backup(imports);
    const files = [
      { name: 'ledger.db', path: copy },
      { name: 'imports.db', path: imports },
      ...context.files.ids().map((id) => ({ name: `attachments/${id}`, path: context.files.path(id) })),
    ];
    const archive = async function* (): AsyncGenerator<Buffer> {
      for (const file of files) {
        const { size } = await stat(file.path);
        yield tarHeader(file.name, size);
        for await (const chunk of createReadStream(file.path, { end: Math.max(0, size - 1) })) yield chunk as Buffer;
        yield padding(size);
      }
      yield Buffer.alloc(BLOCK * 2);
    };
    res.set({
      'Content-Type': 'application/gzip',
      'Content-Disposition': `attachment; filename="expenses-backup-${now().slice(0, 10)}.tar.gz"`,
    });
    await pipeline(Readable.from(archive()), createGzip({ level: 6 }), res);
  } finally {
    await rm(copy, { force: true });
    await rm(imports, { force: true });
  }
}
