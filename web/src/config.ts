import { join, resolve } from 'node:path';
import { z } from 'zod';
import { isZone } from './time.js';

const schema = z.object({
  NODE_ENV: z.enum(['production', 'development', 'test']).default('production'),
  PORT: z.coerce.number().int().min(1).max(65_535).default(3000),
  /** Where to listen. 127.0.0.1 keeps other devices out. Left out, all of them may ask. */
  HOST: z.string().min(1).optional(),
  DATA_DIR: z.string().default('data'),
  MIGRATIONS_DIR: z.string().default('../database'),
  /** The public address, e.g. https://expenses.example.com. Requests from any other site are refused. */
  PUBLIC_URL: z.url({ protocol: /^https?$/ }).default('http://localhost:3000'),
  DEFAULT_TIME_ZONE: z.string().refine(isZone, 'Unknown time zone').default('Asia/Kolkata'),
  MAX_UPLOAD_MB: z.coerce.number().positive().max(2000).default(100),
  BACKUPS_KEPT: z.coerce.number().int().min(1).max(365).default(14),
  /** The program from libheif that turns HEIC photos into JPEG. */
  HEIF_DEC: z.string().min(1).default('heif-dec'),
});

export interface Config {
  readonly production: boolean;
  readonly port: number;
  readonly host: string | null;
  readonly dataDir: string;
  readonly migrationsDir: string;
  readonly origin: string;
  /** Cookies are HTTPS-only whenever the public address is. */
  readonly secure: boolean;
  readonly zone: string;
  readonly maxUploadBytes: number;
  readonly backupsKept: number;
  readonly heifDec: string;
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): Config {
  const parsed = schema.safeParse(env);
  if (!parsed.success) throw new Error(`Invalid configuration:\n${z.prettifyError(parsed.error)}`);
  const value = parsed.data;
  const url = new URL(value.PUBLIC_URL);
  return {
    production: value.NODE_ENV === 'production',
    port: value.PORT,
    host: value.HOST ?? null,
    dataDir: resolve(value.DATA_DIR),
    migrationsDir: resolve(value.MIGRATIONS_DIR),
    origin: url.origin,
    secure: url.protocol === 'https:',
    zone: value.DEFAULT_TIME_ZONE,
    maxUploadBytes: value.MAX_UPLOAD_MB * 1024 * 1024,
    backupsKept: value.BACKUPS_KEPT,
    heifDec: value.HEIF_DEC,
  };
}

export const paths = (config: Config) => ({
  ledger: join(config.dataDir, 'ledger.db'),
  server: join(config.dataDir, 'server.db'),
  imports: join(config.dataDir, 'imports.db'),
  files: join(config.dataDir, 'attachments'),
  temp: join(config.dataDir, 'tmp'),
  backups: join(config.dataDir, 'backups'),
});
