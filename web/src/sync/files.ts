import { createHash } from 'node:crypto';
import { createReadStream, readdirSync } from 'node:fs';
import { rename, rm } from 'node:fs/promises';
import { join } from 'node:path';
import { pipeline } from 'node:stream/promises';

const ID = /^[0-9a-f-]{36}$/;

/** Receipts and photos, one file per attachment, named only by ID so a stored path can never point elsewhere. */
export class FileStore {
  private readonly present: Set<string>;

  constructor(private readonly directory: string) {
    this.present = new Set(readdirSync(directory).filter((name) => ID.test(name)));
  }

  has(id: string): boolean {
    return this.present.has(id);
  }

  path(id: string): string {
    if (!ID.test(id)) throw new RangeError('Not an attachment ID');
    return join(this.directory, id);
  }

  /** Moves a finished upload into place. */
  async keep(id: string, from: string): Promise<void> {
    await rename(from, this.path(id));
    this.present.add(id);
  }

  async remove(id: string): Promise<void> {
    await rm(this.path(id), { force: true });
    this.present.delete(id);
  }

  ids(): string[] {
    return [...this.present];
  }
}

export async function sha256(path: string): Promise<string> {
  const hash = createHash('sha256');
  await pipeline(createReadStream(path), hash);
  return hash.digest('hex');
}
