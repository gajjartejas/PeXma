import type { Router } from 'express';
import * as M from '../db/model.js';
import type { Engine } from '../reporting/engine.js';
import type { OwnerKind } from '../reporting/snapshot.js';
import { type Html, html } from '../views/html.js';
import { form, page, postButton, tool, type View } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { FieldError, Fields } from '../web/fields.js';
import { notFound, param, type Web } from '../web/http.js';
import { listImage, VIEWABLE, withFiles, withImage } from '../web/uploads.js';
import { dayOf, formError, plural, record } from './common.js';
import { filesField, readTag, tagField } from './purchase.js';

const KINDS: Readonly<Record<OwnerKind, { readonly path: string; readonly name: string }>> = {
  EXPENSE: { path: 'expenses', name: 'expense' },
  ITEM: { path: 'items', name: 'item' },
  TRANSACTION: { path: 'transactions', name: 'transaction' },
  SOURCE: { path: 'accounts', name: 'account' },
};
const isKind = (text: string): text is OwnerKind => Object.hasOwn(KINDS, text);

export const formatSize = (bytes: number): string =>
  bytes < 1024 ? `${bytes} B` : bytes < 1024 * 1024 ? `${Math.round(bytes / 1024)} KB` : `${(bytes / 1024 / 1024).toFixed(1)} MB`;

function ownerTitle(engine: Engine, kind: OwnerKind, id: string): string | undefined {
  const { data } = engine;
  if (kind === 'EXPENSE') return data.expense.get(id)?.title;
  if (kind === 'ITEM') return data.item.get(id)?.name;
  if (kind === 'SOURCE') return data.source.get(id)?.name;
  const event = data.event.get(id);
  return event && engine.row(event).title;
}

const ownersOf = (engine: Engine, attachmentId: string): { kind: OwnerKind; id: string }[] => {
  const { data } = engine;
  const find = (kind: OwnerKind, rows: Iterable<{ id: string; attachmentIds: readonly string[] }>) =>
    Iterator.from(rows)
      .filter((row) => row.attachmentIds.includes(attachmentId))
      .map(({ id }) => ({ kind, id }));
  return [
    ...find('EXPENSE', data.expenses),
    ...find('ITEM', data.items),
    ...find('TRANSACTION', data.events),
    ...find('SOURCE', data.sources),
  ];
};

/** The files of a record, with a link to add more. */
export function attachmentsSection(view: View, kind: OwnerKind, id: string): Html {
  const { data } = view.engine;
  const files = data.attachmentIds(kind, id).flatMap((attachment) => data.attachment.get(attachment) ?? []);
  return html`${ui.section('Attachments', ui.link(`/attach/${kind}/${id}`, 'Add files'))}${
    files.length === 0
      ? ui.banner('No receipts or photos yet.')
      : ui.group(
          ...files.map((file) =>
            ui.row({
              title: file.file_name,
              sub: `${M.documentLabel(file)} · ${formatSize(file.size_bytes)}`,
              ...withImage(listImage(file), 'file'),
              href: `/attachments/${file.id}`,
            }),
          ),
        )
  }`;
}

export function attachmentRoutes(web: Web, router: Router): void {
  const { context } = web;

  web.get(router, '/attachments/:id', (view, req) => {
    const { engine } = view;
    const file = record(engine.data.attachment, req, 'That file');
    const owners = ownersOf(engine, file.id);
    const first = owners[0];
    const url = `/attachments/${file.id}/file`;
    const here = context.files.has(file.id);
    const converted = context.photos.converts(file.mime_type);
    return page(view, {
      title: file.file_name,
      context: `${M.documentLabel(file)} · ${formatSize(file.size_bytes)}`,
      back: first ? `/${KINDS[first.kind].path}/${first.id}` : '/more',
      tools: here && tool(`${url}?download=1`, 'Download', 'download'),
      body: html`${
        !here
          ? ui.banner(
              file.size_bytes > context.config.maxUploadBytes
                ? `This file stays on the phone, because it is larger than the ${formatSize(context.config.maxUploadBytes)} this server accepts.`
                : 'This file is still on the phone. It arrives with the phone’s next sync.',
            )
          : !VIEWABLE.has(file.mime_type) && !converted
            ? ui.empty(
                'file',
                'No preview for this type',
                'Download the file to open it.',
                ui.buttonLink(`${url}?download=1`, 'Download', 'primary', 'download'),
              )
            : file.mime_type === 'application/pdf'
              ? ui.empty(
                  'file',
                  'PDF document',
                  'It opens in your browser’s own viewer.',
                  html`<a class="button" href="${url}" target="_blank" rel="noopener">Open PDF</a>`,
                )
              : html`<img class="preview" src="${converted ? `/attachments/${file.id}/preview` : url}" alt="${file.file_name}">`
      }
${ui.section('What it is')}${form(
  view,
  `/attachments/${file.id}/tag`,
  html`${ui.select(Fields.from({ tag: file.tag }), 'tag', 'Document', [['', 'Not set'], ...ui.optionsOf(M.DOCUMENT_TAG)])}<div class="actions"><button class="button plain">Save</button></div>`,
)}
${ui.section('Details')}${ui.details(
  ['Type', `${file.mime_type}${here && converted ? ' · shown as a JPEG copy' : ''}`],
  ['Added', dayOf(engine, file.created_at)],
  ...owners.map(
    ({ kind, id }) =>
      [`Linked ${KINDS[kind].name}`, ui.link(`/${KINDS[kind].path}/${id}`, ownerTitle(engine, kind, id) ?? 'Record')] as const,
  ),
)}
${owners
  .filter(({ kind }) => kind === 'EXPENSE' || kind === 'ITEM')
  .map(({ kind, id }) =>
    postButton(view, `/attachments/${file.id}/detach/${kind}/${id}`, `Remove from this ${KINDS[kind].name}`, {
      icon: 'trash',
      confirm: 'Remove this file from the record?',
    }),
  )}`,
    });
  });

  router.get('/attachments/:id/file', (req, res) => {
    const file = record(context.engine().data.attachment, req, 'That file');
    if (!context.files.has(file.id)) notFound('That file');
    const inline = VIEWABLE.has(file.mime_type) && req.query['download'] === undefined;
    // Uploaded content is never trusted: it cannot run scripts, and unknown types are only ever downloaded.
    res.set({
      // Browsers refuse to show a PDF in a sandbox. Their PDF viewers already keep it apart from this site.
      'Content-Security-Policy': `default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'${file.mime_type === 'application/pdf' ? '' : '; sandbox'}`,
      'Cache-Control': 'private, max-age=86400, immutable',
      'Content-Type': inline ? file.mime_type : 'application/octet-stream',
      'Content-Disposition': `${inline ? 'inline' : 'attachment'}; filename*=UTF-8''${encodeURIComponent(file.file_name)}`,
    });
    res.sendFile(context.files.path(file.id), { cacheControl: false });
  });

  /** A copy that every browser can show. The original stays as it is. */
  router.get('/attachments/:id/preview', async (req, res) => {
    const file = record(context.engine().data.attachment, req, 'That file');
    if (!context.files.has(file.id) || !context.photos.converts(file.mime_type)) return notFound('That preview');
    const jpeg = (await context.photos.jpeg(context.files.path(file.id))) ?? notFound('That preview');
    res.set('Cache-Control', 'private, max-age=86400, immutable').type('image/jpeg').send(jpeg);
  });

  web.form(router, '/attach/:kind/:id', {
    load: (req) => {
      const kind = param(req, 'kind');
      const id = param(req, 'id');
      if (!isKind(kind)) return notFound();
      return { kind, id, title: ownerTitle(context.engine(), kind, id) ?? notFound('That record') };
    },
    initial: () => Fields.from({}),
    render: (view, { kind, id, title }, v) =>
      page(view, {
        title: 'Add files',
        context: title,
        back: `/${KINDS[kind].path}/${id}`,
        body: form(
          view,
          `/attach/${kind}/${id}`,
          html`${formError(v)}${filesField('Photos or files', true)}${tagField(v)}${ui.actions(ui.submit('Add files'))}`,
          {
            files: true,
          },
        ),
      }),
    save: async ({ kind, id }, fields, _req, uploads) => {
      if (uploads.length === 0) throw new FieldError('files', 'Choose a file');
      await withFiles(
        context,
        uploads,
        (files) =>
          context.sql.write(() => {
            for (const file of files) context.writer.attach({ kind, id }, file);
          }),
        readTag(fields),
      );
      return { to: `/${KINDS[kind].path}/${id}`, flash: `${plural(uploads.length, 'file')} added` };
    },
  });

  web.post(router, '/attachments/:id/tag', (fields, req) => {
    const { id } = record(context.engine().data.attachment, req, 'That file');
    const tag = readTag(fields);
    context.writer.tagAttachment(id, tag);
    return { to: `/attachments/${id}`, flash: 'Saved' };
  });

  web.post(router, '/attachments/:file/detach/:kind/:id', (_fields, req) => {
    const kind = param(req, 'kind');
    if (!isKind(kind)) return notFound();
    context.writer.detach({ kind, id: param(req, 'id') }, param(req, 'file'));
    return { to: `/${KINDS[kind].path}/${param(req, 'id')}`, flash: 'File removed' };
  });
}
