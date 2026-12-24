import type { Context } from '../context.js';
import type { AttachmentType } from '../db/model.js';
import { type NewAttachment, newId } from '../ledger/core.js';
import { sha256 } from '../sync/files.js';
import type { Upload } from './http.js';

/** Files a browser may show inside the page. Anything else is only downloaded, so a file can never run as a page here. */
export const VIEWABLE: ReadonlySet<string> = new Set(['image/jpeg', 'image/png', 'image/webp', 'image/gif', 'application/pdf']);

const EXTENSIONS: Readonly<Record<string, string>> = {
  'image/jpeg': 'jpg',
  'image/png': 'png',
  'image/webp': 'webp',
  'image/gif': 'gif',
  'image/heic': 'heic',
  'application/pdf': 'pdf',
};

function typeOf(mime: string): AttachmentType {
  if (mime.startsWith('image/')) return 'IMAGE';
  if (mime === 'application/pdf') return 'PDF';
  if (/spreadsheet|excel|csv/.test(mime)) return 'SPREADSHEET';
  if (/^text\/|word|document|rtf/.test(mime)) return 'DOCUMENT';
  return 'OTHER';
}

/**
 * Stores uploaded files, then saves the records that refer to them. If saving fails, or the form was sent twice, the
 * files that no record refers to are removed again.
 */
export async function withFiles<T>(
  context: Context,
  uploads: readonly Upload[],
  write: (files: readonly NewAttachment[]) => T,
): Promise<T> {
  const files: NewAttachment[] = [];
  try {
    for (const upload of uploads) {
      if (upload.size === 0) continue;
      const id = newId();
      const mime = /^[\w.+-]+\/[\w.+-]+$/.test(upload.mimetype) ? upload.mimetype.toLowerCase() : 'application/octet-stream';
      const extension = EXTENSIONS[mime] ?? (/\.([A-Za-z0-9]{1,8})$/.exec(upload.originalname)?.[1]?.toLowerCase() || 'bin');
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
      });
    }
    return write(files);
  } finally {
    const saved = context.engine().data.attachment;
    await Promise.all(files.filter((file) => !saved.has(file.id)).map((file) => context.files.remove(file.id)));
  }
}
