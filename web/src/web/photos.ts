import { execFile, spawnSync } from 'node:child_process';
import { mkdtemp, readdir, readFile, rm } from 'node:fs/promises';
import { join } from 'node:path';
import { promisify } from 'node:util';

const run = promisify(execFile);

/** What phones save photos as, but most browsers cannot show. */
const HEIC: ReadonlySet<string> = new Set(['image/heic', 'image/heif']);

/** Makes JPEG copies of HEIC photos with libheif's own program. Where that is not installed, they can only be downloaded. */
export class PhotoConverter {
  private readonly installed: boolean;
  private last: Promise<unknown> = Promise.resolve();

  constructor(
    private readonly program: string,
    private readonly temp: string,
  ) {
    this.installed = spawnSync(program, ['--version'], { stdio: 'ignore', timeout: 5000 }).status === 0;
  }

  converts(mime: string): boolean {
    return this.installed && HEIC.has(mime);
  }

  /** One at a time: a photo of 48 megapixels takes about 100 MB of memory. Returns null when the file is not a readable photo. */
  jpeg(path: string): Promise<Buffer | null> {
    const result = this.last.then(() => this.convert(path));
    this.last = result.catch(() => null);
    return result;
  }

  private async convert(path: string): Promise<Buffer | null> {
    const directory = await mkdtemp(join(this.temp, 'photo-'));
    try {
      await run(this.program, ['--quiet', '-q', '82', path, join(directory, 'photo.jpg')], { timeout: 30_000 });
      // A file with several pictures becomes photo-1.jpg, photo-2.jpg and so on.
      const [first] = (await readdir(directory)).sort((a, b) => a.localeCompare(b, 'en', { numeric: true }));
      return first === undefined ? null : await readFile(join(directory, first));
    } catch {
      return null;
    } finally {
      await rm(directory, { recursive: true, force: true });
    }
  }
}
