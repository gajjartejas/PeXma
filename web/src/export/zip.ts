import { createReadStream } from 'node:fs';
import { constants, crc32, createDeflateRaw } from 'node:zlib';

/** A file to put in the archive. Its size and checksum are read beforehand, so that documents can be stored as they are. */
export interface ZipEntry {
  readonly name: string;
  readonly path: string;
  readonly size: number;
  readonly crc32: number;
  /** Text and databases shrink to a fraction. Photos and PDFs hardly do. */
  readonly compress: boolean;
}

const MAX_32 = 0xffffffff;
const MAX_16 = 0xffff;
const UTF8 = 1 << 11;
const SIZES_FOLLOW = 1 << 3;

const u16 = (value: number): Buffer => {
  const bytes = Buffer.alloc(2);
  bytes.writeUInt16LE(value);
  return bytes;
};
const u32 = (value: number): Buffer => {
  const bytes = Buffer.alloc(4);
  bytes.writeUInt32LE(value);
  return bytes;
};
const u64 = (value: number): Buffer => {
  const bytes = Buffer.alloc(8);
  bytes.writeBigUInt64LE(BigInt(value));
  return bytes;
};

/**
 * Writes a ZIP one piece at a time, however large it gets. Every program can read it from start to end without seeking,
 * which is how the phone restores from a cloud drive: stored files name their size first, as that reader requires.
 */
export async function* zip(entries: Iterable<ZipEntry>, at: Date): AsyncGenerator<Buffer> {
  const time = u16((at.getHours() << 11) | (at.getMinutes() << 5) | (at.getSeconds() >> 1));
  const date = u16(((at.getFullYear() - 1980) << 9) | ((at.getMonth() + 1) << 5) | at.getDate());
  const directory: Buffer[] = [];
  let offset = 0;

  for (const entry of entries) {
    if (entry.size >= MAX_32) throw new RangeError(`${entry.name} is too large for the archive`);
    const start = offset;
    const name = Buffer.from(entry.name, 'utf8');
    const how = Buffer.concat([u16(UTF8 | (entry.compress ? SIZES_FOLLOW : 0)), u16(entry.compress ? 8 : 0), time, date]);
    const sizes = (packed: number): Buffer => Buffer.concat([u32(entry.crc32), u32(packed), u32(entry.size)]);
    const header = Buffer.concat([
      u32(0x04034b50),
      u16(20),
      how,
      entry.compress ? Buffer.alloc(12) : sizes(entry.size),
      u16(name.length),
      u16(0),
      name,
    ]);
    yield header;
    offset += header.length;

    let packed = 0;
    let read = 0;
    let checksum = 0;
    const source = createReadStream(entry.path, { highWaterMark: 256 * 1024 }).on('data', (chunk) => {
      read += chunk.length;
      checksum = crc32(chunk, checksum);
    });
    const content = entry.compress ? source.pipe(createDeflateRaw({ level: constants.Z_BEST_SPEED })) : source;
    source.on('error', (error) => content.destroy(error));
    for await (const chunk of content as AsyncIterable<Buffer>) {
      packed += chunk.length;
      yield chunk;
    }
    if (read !== entry.size || checksum !== entry.crc32) throw new Error(`${entry.name} changed while it was read`);
    offset += packed;
    if (entry.compress) {
      const after = Buffer.concat([u32(0x08074b50), sizes(packed)]);
      yield after;
      offset += after.length;
    }

    const far = start >= MAX_32;
    directory.push(
      Buffer.concat([
        u32(0x02014b50),
        u16((3 << 8) | (far ? 45 : 20)),
        u16(far ? 45 : 20),
        how,
        sizes(packed),
        u16(name.length),
        u16(far ? 12 : 0),
        Buffer.alloc(6),
        u32((0o100644 << 16) >>> 0),
        u32(far ? MAX_32 : start),
        name,
        far ? Buffer.concat([u16(1), u16(8), u64(start)]) : Buffer.alloc(0),
      ]),
    );
  }

  const listing = Buffer.concat(directory);
  yield listing;
  const count = directory.length;
  if (offset >= MAX_32 || count >= MAX_16) {
    yield Buffer.concat([
      ...[u32(0x06064b50), u64(44), u16((3 << 8) | 45), u16(45), u32(0), u32(0), u64(count), u64(count)],
      ...[u64(listing.length), u64(offset)],
      ...[u32(0x07064b50), u32(0), u64(offset + listing.length), u32(1)],
    ]);
  }
  const shown = u16(Math.min(count, MAX_16));
  yield Buffer.concat([
    ...[u32(0x06054b50), u16(0), u16(0), shown, shown],
    ...[u32(Math.min(listing.length, MAX_32)), u32(Math.min(offset, MAX_32)), u16(0)],
  ]);
}
