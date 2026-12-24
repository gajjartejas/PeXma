import * as M from '../db/model.js';
import { formatQuantity, fractionDigits, lineTotal } from '../money.js';
import { type Engine, isLive } from '../reporting/engine.js';
import { when } from '../reporting/snapshot.js';
import { bounds, localDate } from '../time.js';
import { balanceLabel } from '../views/ui.js';
import type { ExportContents } from './contents.js';

/** A number or date, written as it is. */
class Plain {
  constructor(readonly text: string) {}
}
type Cell = Plain | string | null | undefined;

/** 139850 paise as 1398.50, without symbols, so that a spreadsheet can calculate with it. */
function decimal(minor: number, currency: string): string {
  const digits = fractionDigits(currency);
  const text = Math.abs(minor)
    .toString()
    .padStart(digits + 1, '0');
  return `${minor < 0 ? '-' : ''}${digits === 0 ? text : `${text.slice(0, -digits)}.${text.slice(-digits)}`}`;
}

/** Quoted where CSV needs it. Text that a spreadsheet would run as a formula gets an apostrophe in front. */
function quoted(value: string): string {
  const safe = /^[=+\-@\t\r]/.test(value) ? `'${value}` : value;
  return /[,"\r\n]|^ | $/.test(safe) ? `"${safe.replaceAll('"', '""')}"` : safe;
}

const row = (...cells: Cell[]): string =>
  `${cells.map((cell) => (cell instanceof Plain ? cell.text : quoted(cell ?? ''))).join(',')}\r\n`;

/**
 * The spreadsheets of an export, as CSV that Excel and Google Sheets open directly. Rows run from oldest to newest.
 * Matches Spreadsheets.kt: a test compares what both apps write.
 */
export class Spreadsheets {
  private readonly live: readonly M.Tx[];
  private readonly paths: ReadonlyMap<string, string>;

  constructor(
    private readonly engine: Engine,
    private readonly contents: ExportContents,
    documents: ReadonlyMap<M.AttachmentRow, string>,
  ) {
    this.live = contents.events.filter(isLive);
    this.paths = new Map([...documents].map(([record, path]) => [record.id, path]));
  }

  files(): Record<string, Generator<string>> {
    return {
      'Transactions.csv': this.transactions(),
      'Items.csv': this.items(),
      'Spending by category.csv': this.categories(),
      'Accounts.csv': this.accounts(),
    };
  }

  private date(event: M.Tx): Plain {
    return new Plain(localDate(when(event), this.engine.zone));
  }

  private merchant(event: M.Tx): string | undefined {
    const id = this.engine.data.effectiveExpense(event)?.platform_id;
    return id ? this.engine.data.platform.get(id)?.name : undefined;
  }

  private category(event: M.Tx): string {
    const { data } = this.engine;
    const [first] = event.allocations;
    if (first && event.allocations.length === 1) return data.categoryPath(first.category_id);
    return event.allocations
      .map((share) => `${data.categoryPath(share.category_id)} ${decimal(share.amount_minor, share.currency)}`)
      .join('; ');
  }

  /** One row for each account a transaction touches, so that a transfer shows on both sides. */
  private *transactions(): Generator<string> {
    const { data, currency } = this.engine;
    yield row(
      ...['Date', 'Type', 'Title', 'Merchant', 'Account', 'Paid via', 'Category', 'Money out', 'Money in', 'Currency'],
      ...[
        'Original amount',
        'Original currency',
        `Effect on spending (${currency})`,
        'Status',
        'Linked to',
        'Notes',
        'Documents',
      ],
    );
    for (const event of this.live) {
      const impact = this.engine.impact(event);
      const expense = event.expense_id === null ? undefined : data.expense.get(event.expense_id);
      const bought = event.type === 'PURCHASE' ? expense : undefined;
      const origin = data.relatedPurchase(event.id);
      const state =
        impact?.signed === null
          ? `, no ${currency} value yet`
          : event.archived_at !== null || (expense?.archived_at ?? null) !== null
            ? ', archived'
            : '';
      const files = [...(bought?.attachmentIds ?? []), ...event.attachmentIds].flatMap((id) => this.paths.get(id) ?? []);
      for (const [index, entry] of (event.entries.length > 0 ? event.entries : [null]).entries()) {
        const method = entry?.payment_method_id ? data.method.get(entry.payment_method_id) : undefined;
        const amount = entry && new Plain(decimal(entry.amount_minor, entry.currency));
        const foreign = entry?.currency !== event.currency;
        yield row(
          this.date(event),
          M.TX_TYPE[event.type],
          this.engine.row(event).title,
          this.merchant(event),
          entry && data.source.get(entry.payment_source_id)?.name,
          method?.type === 'UNKNOWN' ? null : method?.name,
          this.category(event),
          entry?.direction === 'DEBIT' ? amount : null,
          entry?.direction === 'CREDIT' ? amount : null,
          entry?.currency,
          foreign ? new Plain(decimal(event.amount_minor, event.currency)) : null,
          foreign ? event.currency : null,
          index === 0 && impact && impact.signed !== null ? new Plain(decimal(impact.signed, currency)) : null,
          M.TX_STATUS[event.status] + state,
          origin && origin.id !== event.id ? `${this.engine.row(origin).title}, ${this.date(origin).text}` : null,
          [event.notes, bought?.description].filter((text) => text != null).join(' · '),
          [...new Set(files)].sort().join('; '),
        );
      }
    }
  }

  private *items(): Generator<string> {
    const { data } = this.engine;
    yield row(
      ...['Date', 'Purchase', 'Merchant', 'Item', 'Brand', 'Item type', 'Catalog category', 'Quantity', 'Unit price', 'Discount'],
      ...['Total', 'Currency', 'Notes'],
    );
    const seen = new Set<string>();
    for (const event of this.live) {
      if (event.type !== 'PURCHASE' || event.expense_id === null || seen.has(event.expense_id)) continue;
      seen.add(event.expense_id);
      for (const line of data.expense.get(event.expense_id)?.lines ?? []) {
        const item = data.item.get(line.item_id);
        const currency = line.currency ?? event.currency;
        const money = (minor: number | null): Plain | null => (minor === null ? null : new Plain(decimal(minor, currency)));
        yield row(
          this.date(event),
          this.engine.row(event).title,
          this.merchant(event),
          item?.name,
          item?.company,
          item && M.ITEM_TYPE[item.category],
          (item?.categoryIds ?? [])
            .map((id) => data.categoryPath(id))
            .sort()
            .join('; '),
          new Plain(formatQuantity(line.quantity)),
          money(line.unit_price_minor),
          money(line.discount_minor),
          money(lineTotal(line.quantity, line.unit_price_minor, line.discount_minor)),
          currency,
          line.notes,
        );
      }
    }
  }

  /** One row for each category share. Added up, they are the net spending of the period. */
  private *categories(): Generator<string> {
    const { data, currency } = this.engine;
    yield row('Date', 'Type', 'Title', 'Merchant', 'Category', 'Subcategory', `Amount (${currency})`);
    for (const event of this.live) {
      const impact = this.engine.impact(event);
      for (const [id, share] of impact ? this.engine.shares(impact) : []) {
        const path = id === null ? [] : [...data.ancestors(id).map((above) => above.name)].reverse();
        const [top, ...below] = [...path, data.categoryName(id)];
        yield row(
          this.date(event),
          M.TX_TYPE[event.type],
          this.engine.row(event).title,
          this.merchant(event),
          top,
          below.join(' › '),
          new Plain(decimal(share, currency)),
        );
      }
    }
  }

  private *accounts(): Generator<string> {
    const { data, zone } = this.engine;
    yield row(
      ...['Account', 'Type', 'Institution', 'Last digits', 'Currency', 'Shows', 'Balance at start', 'Money out', 'Money in'],
      'Balance at end',
    );
    const start = this.contents.period === null ? '' : bounds(this.contents.period, zone)[0];
    const before = new Map<string, number>();
    const out = new Map<string, number>();
    const into = new Map<string, number>();
    const add = (sums: Map<string, number>, id: string, amount: number): void => void sums.set(id, (sums.get(id) ?? 0) + amount);
    if (start !== '')
      for (const event of data.events) {
        if (event.status !== 'POSTED' || when(event) >= start) continue;
        for (const entry of event.entries)
          add(before, entry.payment_source_id, entry.direction === 'CREDIT' ? entry.amount_minor : -entry.amount_minor);
      }
    for (const event of this.live) {
      if (event.status !== 'POSTED') continue;
      for (const entry of event.entries)
        add(entry.direction === 'DEBIT' ? out : into, entry.payment_source_id, entry.amount_minor);
    }
    for (const source of data.sources) {
      const sign = source.balance_kind === 'LIABILITY' ? -1 : 1;
      const opening = source.opening_balance_minor + sign * (before.get(source.id) ?? 0);
      const paid = out.get(source.id) ?? 0;
      const received = into.get(source.id) ?? 0;
      const money = (minor: number): Plain => new Plain(decimal(minor, source.currency));
      yield row(
        source.name,
        M.SOURCE_TYPE[source.type],
        source.institution_name,
        source.masked_number,
        source.currency,
        balanceLabel(source),
        money(opening),
        money(paid),
        money(received),
        money(opening + sign * (received - paid)),
      );
    }
  }
}
