import { readdir, rm, stat } from 'node:fs/promises';
import { join } from 'node:path';
import type { Context } from './context.js';
import { now } from './time.js';

const HOUR = 3_600_000;

/** Copies the ledger while it is in use, then removes the oldest copies beyond the number kept. */
export async function backUp(context: Context): Promise<string> {
  const { backups } = context.paths;
  const file = join(backups, `ledger-${now().slice(0, 10)}.db`);
  await rm(file, { force: true });
  await context.sql.db.backup(file);
  const kept = (await readdir(backups)).filter((name) => /^ledger-\d{4}-\d{2}-\d{2}\.db$/.test(name)).sort();
  await Promise.all(kept.slice(0, -context.config.backupsKept).map((name) => rm(join(backups, name))));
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
