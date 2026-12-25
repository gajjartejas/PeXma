import { mkdirSync, readdirSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { ImportFiles } from './agent/files.js';
import { Importer } from './agent/importer.js';
import { AuthStore } from './auth/store.js';
import { type Config, paths } from './config.js';
import { migrate, Sql } from './db/sql.js';
import { ensureDefaults } from './ledger/seed.js';
import { LedgerWriter } from './ledger/writer.js';
import { Engine } from './reporting/engine.js';
import { SnapshotCache } from './reporting/snapshot.js';
import { FileStore } from './sync/files.js';
import { now } from './time.js';
import { PhotoConverter } from './web/photos.js';

/** Everything a request needs, created once at startup. */
export class Context {
  readonly paths: ReturnType<typeof paths>;
  readonly sql: Sql;
  readonly writer: LedgerWriter;
  readonly auth: AuthStore;
  readonly files: FileStore;
  readonly photos: PhotoConverter;
  /** What AI agents imported, and from which files. */
  readonly imports: ImportFiles;
  readonly importer: Importer;
  private readonly cache: SnapshotCache;

  constructor(readonly config: Config) {
    this.paths = paths(config);
    for (const directory of [config.dataDir, this.paths.files, this.paths.temp, this.paths.backups])
      mkdirSync(directory, { recursive: true, mode: 0o700 });
    // Whatever an interrupted upload or backup left behind.
    for (const name of readdirSync(this.paths.temp)) rmSync(join(this.paths.temp, name), { force: true, recursive: true });
    this.sql = new Sql(this.paths.ledger);
    migrate(this.sql, config.migrationsDir);
    ensureDefaults(this.sql, now(), config.zone);
    this.writer = new LedgerWriter(this.sql);
    this.auth = new AuthStore(this.paths.server);
    this.files = new FileStore(this.paths.files);
    this.imports = new ImportFiles(this.paths.imports);
    this.photos = new PhotoConverter(config.heifDec, this.paths.temp);
    this.cache = new SnapshotCache(this.sql);
    this.importer = new Importer(this);
  }

  /** The current reports, reused until a record changes. */
  engine(): Engine {
    return new Engine(this.cache.get());
  }

  /** Attachments that were synced before their file was, except those too large to be accepted. */
  missingFiles(limit: number): string[] {
    return this.sql
      .all<{ id: string }>('SELECT id FROM attachment WHERE size_bytes <= ? ORDER BY created_at', this.config.maxUploadBytes)
      .filter((row) => !this.files.has(row.id))
      .slice(0, limit)
      .map((row) => row.id);
  }

  close(): void {
    this.sql.close();
    this.auth.close();
    this.imports.close();
  }
}
