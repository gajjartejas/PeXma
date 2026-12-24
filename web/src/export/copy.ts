import { readFileSync } from 'node:fs';
import { isMainThread, parentPort, Worker, workerData } from 'node:worker_threads';
import Database from 'better-sqlite3';

/**
 * The slow part of an export: copying the database, and cutting the copy down to a period. It runs beside the server in
 * its own thread, because it takes seconds for a large ledger and pages would wait for it. This file imports nothing of
 * the app, so that a thread can start from it.
 */
export type CopyJob =
  | { readonly job: 'copy'; readonly from: string; readonly to: string }
  /** Turns a copy into the database to hand out, with the script that the phone uses too. */
  | {
      readonly job: 'prepare';
      readonly from: string;
      readonly to: string;
      readonly script: string;
      readonly period: readonly [start: string, end: string] | null;
    };

export function run(job: CopyJob): void {
  const db = new Database(job.from, { fileMustExist: true });
  try {
    if (job.job === 'prepare') {
      // Nobody needs this copy if it fails halfway, so it goes without the safety net.
      db.pragma('journal_mode = OFF');
      db.pragma('synchronous = OFF');
      db.pragma('foreign_keys = OFF');
      db.transaction(() => {
        if (job.period) {
          db.exec('CREATE TEMP TABLE period(start TEXT, finish TEXT)');
          db.prepare('INSERT INTO period VALUES (?, ?)').run(...job.period);
        }
        db.exec(readFileSync(job.script, 'utf8'));
      })();
    }
    // Writes only what is in use, so nothing of a deleted record stays behind.
    db.prepare('VACUUM INTO ?').run(job.to);
  } finally {
    db.close();
  }
}

export async function runBeside(job: CopyJob): Promise<void> {
  const worker = new Worker(new URL(import.meta.url), {
    workerData: job,
    execArgv: [],
    resourceLimits: { maxOldGenerationSizeMb: 32 },
  });
  await new Promise<void>((resolve, reject) => {
    worker.once('error', reject);
    worker.once('exit', (code) => (code === 0 ? resolve() : reject(new Error(`Copying the ledger stopped with code ${code}`))));
  });
}

if (!isMainThread && parentPort && (workerData as Partial<CopyJob> | null)?.job) run(workerData as CopyJob);
