import * as M from '../db/model.js';
import { type Snapshot, when } from '../reporting/snapshot.js';
import { bounds, type DateRange, localDate } from '../time.js';

const TITLE = 60;
const FILE_NAME = 80;

/** Text that can be part of a file name on every system. Some programs cannot unpack names with emoji. */
function clean(text: string, limit: number, keepEnd = false): string {
  const trim = (value: string): string => value.replace(/^[ .]+|[ .]+$/g, '');
  const name = trim(
    text
      .replace(/[\uD800-\uDFFF]/g, '')
      .replace(/[\\/:*?"<>|\p{Cc}]/gu, ' ')
      .replace(/ +/g, ' '),
  );
  return trim(keepEnd ? name.slice(-limit) : name.slice(0, limit)) || 'Untitled';
}

/**
 * What an export of a period holds, or of everything when the period is null. These are the records that
 * database/export-period.sql keeps. Matches ExportContents.kt, so both apps make the same files.
 */
export class ExportContents {
  /** The events dated in the period, oldest first. */
  readonly events: readonly M.Tx[];

  constructor(
    readonly data: Snapshot,
    readonly period: DateRange | null,
    readonly zone: string,
  ) {
    this.events = (period === null ? data.events : data.eventsBetween(...bounds(period, zone))).toReversed();
  }

  /** The events, and the earlier purchases that cashback, refunds and corrections among them refer to. */
  private withOrigins(): Iterable<M.Tx> {
    if (this.period === null) return this.events;
    const found = new Set(this.events);
    for (const event of found)
      for (const link of this.data.parentLinks(event.id)) {
        const target = this.data.event.get(link.target_transaction_id);
        if (target) found.add(target);
      }
    return found;
  }

  /** Every document in the export with its path in the ZIP, such as “Documents/2026-10-22 Amazon order - Invoice - scan.pdf”. */
  documents(): Map<M.AttachmentRow, string> {
    const { data } = this;
    const events = [...this.withOrigins()];
    const picked = <T>(map: ReadonlyMap<string, T>, ids: Iterable<string | null>): T[] =>
      [...new Set(ids)].flatMap((id) => (id === null ? [] : (map.get(id) ?? [])));
    const all = this.period === null;
    const expenses = all
      ? [...data.expenses]
      : picked(
          data.expense,
          events.map((event) => event.expense_id),
        );
    const items = all
      ? data.items
      : picked(
          data.item,
          expenses.flatMap((expense) => expense.lines.map((line) => line.item_id)),
        );
    const merchants = all
      ? data.platforms
      : picked(
          data.platform,
          expenses.map((expense) => expense.platform_id),
        );

    // A document used in several places is named after the first of these.
    const names = new Map<string, { readonly order: string; readonly path: string }>();
    const name = (ids: readonly string[], rank: number, text: string, folder = ''): void => {
      const order = `${rank} ${text}`;
      for (const id of ids) {
        const known = names.get(id);
        if (!known || order < known.order) names.set(id, { order, path: text === '' ? folder : `${folder}${text} - ` });
      }
    };
    for (const row of expenses) name(row.attachmentIds, 0, `${row.date} ${clean(row.title, TITLE)}`);
    for (const event of events) {
      if (event.attachmentIds.length === 0) continue;
      const title = data.effectiveExpense(event)?.title ?? event.description ?? M.TX_TYPE[event.type];
      name(event.attachmentIds, 1, `${localDate(when(event), this.zone)} ${clean(title, TITLE)}`);
    }
    for (const row of items) name(row.attachmentIds, 2, clean(row.name, TITLE), 'Items/');
    for (const row of merchants)
      if (row.logo_attachment_id !== null) name([row.logo_attachment_id], 3, clean(row.name, TITLE), 'Merchants/');
    // Every account and category is in the database of a period too, but only the payment methods that it needs.
    const methods = new Set(events.flatMap((event) => event.entries.map((entry) => entry.payment_method_id)));
    const icon = (id: string | null): string[] => (id === null ? [] : [id]);
    for (const row of data.sources) name(icon(row.icon_attachment_id), 4, clean(row.name, TITLE), 'Accounts/');
    for (const row of data.methods)
      if (all || row.type === 'UNKNOWN' || methods.has(row.id))
        name(icon(row.icon_attachment_id), 5, clean(row.name, TITLE), 'Payment methods/');
    for (const row of data.categories) name(icon(row.icon_attachment_id), 6, clean(row.name, TITLE), 'Categories/');
    if (all) {
      for (const row of data.sources) name(row.attachmentIds, 4, clean(row.name, TITLE), 'Accounts/');
      // Taking a document off a record leaves it in the ledger, whose history still refers to it.
      name(
        data.attachments.map((row) => row.id),
        7,
        '',
        'Removed/',
      );
    }

    const used = new Set<string>();
    const found = [...names].flatMap(([id, { path }]) => {
      const row = data.attachment.get(id);
      const tag = row && M.isTag(row.tag) ? `${M.DOCUMENT_TAG[row.tag]} - ` : '';
      return row ? [{ row, path: `Documents/${path}${tag}${clean(row.file_name, FILE_NAME, true)}` }] : [];
    });
    found.sort((a, b) => (a.path < b.path ? -1 : a.path > b.path ? 1 : a.row.id < b.row.id ? -1 : 1));
    return new Map(
      found.map(({ row, path }) => {
        const [, start = path, end = ''] = /^(.*)(\.[^./]*)$/s.exec(path) ?? [];
        let unique = path;
        for (let copy = 2; used.has(unique.toLowerCase()); copy++) unique = `${start} (${copy})${end}`;
        used.add(unique.toLowerCase());
        return [row, unique];
      }),
    );
  }
}
