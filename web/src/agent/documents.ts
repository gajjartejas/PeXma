import { readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import type { ContentBlock } from '@modelcontextprotocol/server';
import type { Context } from '../context.js';
import * as M from '../db/model.js';
import { LedgerError, newId } from '../ledger/core.js';
import type { AttachmentOwner } from '../ledger/records.js';
import { sha256 } from '../sync/files.js';
import { typeOf } from '../web/uploads.js';
import type { Importer } from './importer.js';

/** Scripts send bytes without saying what they are, so the ending of the name decides. */
const TYPES: Readonly<Record<string, string>> = {
  pdf: 'application/pdf',
  jpg: 'image/jpeg',
  jpeg: 'image/jpeg',
  png: 'image/png',
  webp: 'image/webp',
  gif: 'image/gif',
  heic: 'image/heic',
  avif: 'image/avif',
  bmp: 'image/bmp',
  tif: 'image/tiff',
  tiff: 'image/tiff',
  svg: 'image/svg+xml',
  csv: 'text/csv',
  tsv: 'text/tab-separated-values',
  txt: 'text/plain',
  md: 'text/markdown',
  html: 'text/html',
  htm: 'text/html',
  json: 'application/json',
  xml: 'application/xml',
  eml: 'message/rfc822',
  mbox: 'application/mbox',
  xls: 'application/vnd.ms-excel',
  xlsx: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  ods: 'application/vnd.oasis.opendocument.spreadsheet',
  doc: 'application/msword',
  docx: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  zip: 'application/zip',
  mp4: 'video/mp4',
  mov: 'video/quicktime',
  mp3: 'audio/mpeg',
  m4a: 'audio/mp4',
};

/** What a tool answers when it is not only text. */
export class Content {
  constructor(readonly parts: readonly ContentBlock[]) {}
}
const PICTURES: ReadonlySet<string> = new Set(['image/png', 'image/jpeg', 'image/webp', 'image/gif']);
const isText = (type: string): boolean =>
  type.startsWith('text/') || ['application/json', 'application/xml', 'message/rfc822', 'application/mbox'].includes(type);
const MAX_CHARACTERS = 60_000;
const MAX_INLINE = 8 * 1024 * 1024;

export interface Owner {
  readonly kind: 'transaction' | 'item' | 'account';
  readonly id: string;
}

/** Documents that agents bring. The same content is stored once. */
export class DocumentStore {
  constructor(
    private readonly context: Context,
    private readonly importer: Importer,
  ) {}

  /** The record that a document goes with. That of a purchase is its expense, as in the apps. */
  owner({ kind, id }: Owner): AttachmentOwner {
    const { data } = this.context.engine();
    if (kind === 'item' && data.item.has(id)) return { kind: 'ITEM', id };
    if (kind === 'account' && data.source.has(id)) return { kind: 'SOURCE', id };
    const event = kind === 'transaction' ? data.event.get(id) : undefined;
    if (!event) throw new LedgerError(`There is no ${kind} ${id}`);
    return event.expense_id ? { kind: 'EXPENSE', id: event.expense_id } : { kind: 'TRANSACTION', id };
  }

  /** A document in the form that an assistant can look at. */
  async read(id: string, from: number): Promise<Content> {
    const { config, files } = this.context;
    const row = this.context.engine().data.attachment.get(id);
    if (!row || !files.has(id)) throw new LedgerError(`There is no document ${id}`);
    const about = (more: object = {}) => ({
      type: 'text' as const,
      text: JSON.stringify({ name: row.file_name, type: row.mime_type, bytes: row.size_bytes, ...more }),
    });
    if (row.size_bytes > MAX_INLINE)
      return new Content([
        about({ too_large: `Fetch it with a token from get_upload_access: GET ${config.origin}/mcp/documents/${id}` }),
      ]);
    const bytes = await readFile(files.path(id));
    if (isText(row.mime_type)) {
      const text = bytes.toString('utf8');
      const end = from + MAX_CHARACTERS;
      return new Content([
        about({ characters: text.length, ...(end < text.length && { continue_with_from_character: end }) }),
        { type: 'text', text: text.slice(from, end) },
      ]);
    }
    const data = bytes.toString('base64');
    return new Content([
      about(),
      PICTURES.has(row.mime_type)
        ? { type: 'image', data, mimeType: row.mime_type }
        : { type: 'resource', resource: { uri: `expenses://documents/${id}`, mimeType: row.mime_type, blob: data } },
    ]);
  }

  async addText(name: string, text: string, tag: M.DocumentTag | null, record: Owner | null): Promise<M.AttachmentRow> {
    const path = join(this.context.paths.temp, newId());
    await writeFile(path, text, { mode: 0o600 });
    return this.add(path, Buffer.byteLength(text), name, tag, record);
  }

  /** Takes a file from the temporary folder. One that an import knows goes with what was imported from it. */
  async add(path: string, size: number, name: string, tag: M.DocumentTag | null, record: Owner | null): Promise<M.AttachmentRow> {
    const { sql, files, imports } = this.context;
    const target = record && this.owner(record);
    const checksum = await sha256(path);
    const known = imports.bySha(checksum);
    const { writer } = this.importer;
    let row = sql.one<M.AttachmentRow>('SELECT * FROM attachment WHERE checksum = ? ORDER BY created_at LIMIT 1', checksum);
    if (!row || !files.has(row.id)) {
      const id = row?.id ?? newId();
      const ending = /\.([A-Za-z0-9]{1,8})$/.exec(name)?.[1]?.toLowerCase() ?? '';
      const mimeType = TYPES[ending] ?? 'application/octet-stream';
      await files.keep(id, path);
      const guess =
        known?.kind === 'order' ? 'ORDER' : known && known.kind !== 'email' && known.kind !== 'other' ? 'STATEMENT' : null;
      writer.keep({
        id,
        fileName:
          name
            .split(/[\\/]/)
            .at(-1)
            ?.replace(/\p{Cc}/gu, '_')
            .slice(-120) || 'document',
        localPath: `attachments/${id}.${ending || 'bin'}`,
        mimeType,
        type: typeOf(mimeType),
        sizeBytes: size,
        checksum,
        tag: tag ?? M.guessTag(name) ?? guess,
      });
      row = sql.one<M.AttachmentRow>('SELECT * FROM attachment WHERE id = ?', id);
    } else if (tag !== null) writer.tagAttachment(row.id, tag);
    if (!row) throw new LedgerError('The document was not saved');
    if (target) writer.put(target, row.id);
    if (known) {
      imports.remember(checksum, { document_id: row.id });
      this.importer.fileDocument(known.id);
    }
    return row;
  }
}
