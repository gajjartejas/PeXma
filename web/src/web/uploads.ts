import type { Context } from '../context.js';
import { type AttachmentType, type DocumentTag, guessTag } from '../db/model.js';
import { type NewAttachment, newId } from '../ledger/core.js';
import { sha256 } from '../sync/files.js';
import type { Upload } from './http.js';

/** Files a browser may show inside the page. Anything else is only downloaded, so a file can never run as a page here. */
export const VIEWABLE: ReadonlySet<string> = new Set([
  'image/jpeg',
  'image/png',
  'image/webp',
  'image/gif',
  'image/avif',
  'image/bmp',
  'image/x-ms-bmp',
  'image/x-icon',
  'image/vnd.microsoft.icon',
  'application/pdf',
]);

/** Lists show a picture beside its name only when it is light. A few phone photos at full size would be heavier than the page. */
const LIGHT = 300_000;
export const listImage = (file: {
  readonly id: string;
  readonly mime_type: string;
  readonly size_bytes: number;
}): string | null =>
  file.mime_type.startsWith('image/') && VIEWABLE.has(file.mime_type) && file.size_bytes <= LIGHT
    ? `/attachments/${file.id}/file`
    : null;

/** What to put beside a name in a list: the picture, or an icon in its place. */
export const withImage = <I extends string>(image: string | null, icon: I): { readonly image: string } | { readonly icon: I } =>
  image === null ? { icon } : { image };

const EXTENSIONS: Readonly<Record<string, string>> = {
  'image/jpeg': 'jpg',
  'image/png': 'png',
  'image/webp': 'webp',
  'image/gif': 'gif',
  'image/heic': 'heic',
  'application/pdf': 'pdf',
};

/** Newer photo types that some browsers send without saying what they are. */
const PHOTOS: Readonly<Record<string, string>> = { heic: 'image/heic', heif: 'image/heif', avif: 'image/avif' };

function mimeOf(upload: Upload): string {
  const mime = /^[\w.+-]+\/[\w.+-]+$/.test(upload.mimetype) ? upload.mimetype.toLowerCase() : 'application/octet-stream';
  return mime === 'application/octet-stream' ? (PHOTOS[extensionOf(upload)] ?? mime) : mime;
}

const extensionOf = (upload: Upload): string => /\.([A-Za-z0-9]{1,8})$/.exec(upload.originalname)?.[1]?.toLowerCase() ?? '';

export function typeOf(mime: string): AttachmentType {
  if (mime.startsWith('image/')) return 'IMAGE';
  if (mime === 'application/pdf') return 'PDF';
  if (/spreadsheet|excel|csv/.test(mime)) return 'SPREADSHEET';
  if (/^text\/|word|document|rtf/.test(mime)) return 'DOCUMENT';
  return 'OTHER';
}

/**
 * Stores uploaded files, then saves the records that refer to them. If saving fails, or the form was sent twice, the
 * files that no record refers to are removed again. Without a tag, each file gets the one its name suggests.
 */
export async function withFiles<T>(
  context: Context,
  uploads: readonly Upload[],
  write: (files: readonly NewAttachment[]) => T,
  tag: DocumentTag | null = null,
): Promise<T> {
  const files: NewAttachment[] = [];
  try {
    for (const upload of uploads) {
      if (upload.size === 0) continue;
      const id = newId();
      const mime = mimeOf(upload);
      const extension = EXTENSIONS[mime] ?? (extensionOf(upload) || 'bin');
      const checksum = await sha256(upload.path);
      await context.files.keep(id, upload.path);
      files.push({
        id,
        fileName: upload.originalname.replace(/[\p{Cc}/\\]/gu, '_').slice(-120) || 'attachment',
        localPath: `attachments/${id}.${extension}`, // Where the phone app keeps it. The server uses only the ID.
        mimeType: mime,
        type: typeOf(mime),
        sizeBytes: upload.size,
        checksum,
        tag: tag ?? guessTag(upload.originalname),
      });
    }
    return write(files);
  } finally {
    const saved = context.engine().data.attachment;
    await Promise.all(files.filter((file) => !saved.has(file.id)).map((file) => context.files.remove(file.id)));
  }
}
