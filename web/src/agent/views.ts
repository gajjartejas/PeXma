import type { Context } from '../context.js';
import * as M from '../db/model.js';
import { toInput } from '../money.js';
import { type Engine, isLive } from '../reporting/engine.js';
import { type Snapshot, when } from '../reporting/snapshot.js';
import { addDays, type DateRange, localDate, monthOf } from '../time.js';

/** The ledger as agents read it: names beside IDs, decimal amounts, and nothing that is empty. */

type Json = Readonly<Record<string, unknown>>;
const full = (row: Json): Json =>
  Object.fromEntries(
    Object.entries(row).filter(
      ([, value]) => value !== null && value !== undefined && !(Array.isArray(value) && value.length === 0),
    ),
  );

export const accountView = (row: M.Source): Json =>
  full({
    id: row.id,
    name: row.name,
    type: row.type,
    institution: row.institution_name,
    last_digits: row.masked_number,
    currency: row.currency,
    [row.balance_kind === 'LIABILITY' ? 'amount_owed' : 'balance']: toInput(row.balance, row.currency),
    opening_balance: toInput(row.opening_balance_minor, row.currency),
    credit_limit: row.credit_limit_minor === null ? null : toInput(row.credit_limit_minor, row.currency),
    statement_day: row.bill_date,
    due_day: row.bill_payment_due_date,
    status: row.archived_at === null ? row.status : 'ARCHIVED',
  });

export const documentView = (row: M.AttachmentRow): Json =>
  full({
    id: row.id,
    name: row.file_name,
    tag: row.tag,
    type: row.mime_type,
    bytes: row.size_bytes,
    added: row.created_at.slice(0, 10),
  });

const categoryOf = (data: Snapshot, event: M.Tx): string | string[] | null => {
  const ids = event.allocations.length > 0 ? event.allocations.map((row) => row.category_id) : event.labels;
  const paths = [...new Set(ids)].map((id) => data.categoryPath(id));
  return paths.length > 1 ? paths : (paths[0] ?? null);
};

export function transactionView(engine: Engine, event: M.Tx): Json {
  const { data } = engine;
  const expense = event.expense_id === null ? undefined : data.expense.get(event.expense_id);
  const method = event.entries
    .map((entry) => data.method.get(entry.payment_method_id ?? ''))
    .find((row) => row && row.type !== 'UNKNOWN');
  return full({
    id: event.id,
    date: localDate(when(event), engine.zone),
    type: event.type,
    status: event.status,
    title: expense?.title ?? event.description,
    amount: toInput(event.amount_minor, event.currency),
    currency: event.currency,
    merchant: data.platform.get(expense?.platform_id ?? '')?.name,
    category: categoryOf(data, event),
    accounts: event.entries.map((entry) => ({
      account: data.source.get(entry.payment_source_id)?.name,
      direction: entry.direction === 'DEBIT' ? 'out' : 'in',
      ...(entry.currency !== event.currency && { amount: toInput(entry.amount_minor, entry.currency), currency: entry.currency }),
    })),
    payment_method: method?.name,
    reference: event.external_transaction_id,
    notes: event.notes,
    items: expense?.lines.length || null,
    documents: event.attachmentIds.length + (expense?.attachmentIds.length ?? 0) || null,
  });
}

/** One transaction with its items, documents, links and the files that it came from. */
export function detailView(context: Context, engine: Engine, event: M.Tx): Json {
  const { data } = engine;
  const expense = event.expense_id === null ? undefined : data.expense.get(event.expense_id);
  const link = (id: string, type: string): Json => {
    const other_ = data.event.get(id);
    return full({
      id,
      relation: type,
      ...(other_ && { title: engine.row(other_).title, amount: toInput(other_.amount_minor, other_.currency) }),
    });
  };
  return full({
    ...transactionView(engine, event),
    description: expense?.description,
    necessity: expense?.necessity,
    subscription: expense?.is_subscription == null ? null : expense.is_subscription === 1,
    split:
      event.allocations.length > 1
        ? event.allocations.map((row) => ({
            category: data.categoryPath(row.category_id),
            amount: toInput(row.amount_minor, row.currency),
          }))
        : null,
    items: expense?.lines.map((line) => {
      const item = data.item.get(line.item_id);
      const currency = line.currency ?? event.currency;
      return full({
        id: line.item_id,
        name: item?.name,
        brand: item?.company,
        quantity: line.quantity,
        unit_price: line.unit_price_minor === null ? null : toInput(line.unit_price_minor, currency),
        discount: line.discount_minor ? toInput(line.discount_minor, currency) : null,
      });
    }),
    documents: [...event.attachmentIds, ...(expense?.attachmentIds ?? [])].flatMap((id) => {
      const file = data.attachment.get(id);
      return file ? [documentView(file)] : [];
    }),
    linked: [
      ...(data.linksFrom.get(event.id) ?? []).map((row) => link(row.target_transaction_id, M.LINK_TYPE[row.type])),
      ...(data.linksTo.get(event.id) ?? []).map((row) => link(row.source_transaction_id, `${M.LINK_TYPE[row.type]} this`)),
    ],
    imported_from: context.imports.evidenceOf(event.id).map((row) => ({
      file: context.imports.file(row.file_id)?.name,
      file_id: row.file_id,
      line: row.row_key,
      date: row.date,
    })),
  });
}

export interface Search {
  readonly text?: string | undefined;
  readonly from?: string | undefined;
  readonly to?: string | undefined;
  readonly accountId?: string | undefined;
  readonly categoryId?: string | undefined;
  readonly merchantId?: string | undefined;
  readonly type?: M.TxType | undefined;
  readonly status?: M.TxStatus | undefined;
  readonly min?: number | undefined;
  readonly max?: number | undefined;
  readonly uncategorized?: boolean | undefined;
  readonly withoutDocuments?: boolean | undefined;
  readonly withoutMerchant?: boolean | undefined;
}

export const isUncategorized = (event: M.Tx): boolean =>
  ['PURCHASE', 'REFUND'].includes(event.type) && isLive(event) && event.allocations.length === 0 && event.labels.length === 0;

/** Transactions that match everything asked, newest first. Cancelled ones only when asked for. */
export function find(engine: Engine, search: Search): M.Tx[] {
  const { data } = engine;
  const list = search.text?.toLowerCase().split(/\s+/).filter(Boolean) ?? [];
  const wanted = search.categoryId === undefined ? null : data.withDescendants(search.categoryId);
  return data.events.filter((event) => {
    if (search.status ? event.status !== search.status : !isLive(event)) return false;
    if (search.type && event.type !== search.type) return false;
    if (search.from || search.to) {
      const date = localDate(when(event), engine.zone);
      if ((search.from && date < search.from) || (search.to && date > search.to)) return false;
    }
    if (search.accountId && !event.entries.some((entry) => entry.payment_source_id === search.accountId)) return false;
    if (search.min !== undefined && event.amount_minor < search.min) return false;
    if (search.max !== undefined && event.amount_minor > search.max) return false;
    const expense = event.expense_id === null ? undefined : data.expense.get(event.expense_id);
    if (search.merchantId && expense?.platform_id !== search.merchantId) return false;
    if (search.withoutMerchant && (event.type !== 'PURCHASE' || expense?.platform_id)) return false;
    if (search.uncategorized && !isUncategorized(event)) return false;
    if (wanted && ![...event.allocations.map((row) => row.category_id), ...event.labels].some((id) => wanted.has(id)))
      return false;
    if (search.withoutDocuments && event.attachmentIds.length + (expense?.attachmentIds.length ?? 0) > 0) return false;
    if (list.length === 0) return true;
    const text = engine.searchText(event);
    return list.every((word) => text.includes(word));
  });
}

export const REPORT_BY = ['category', 'subcategory', 'merchant', 'account', 'month', 'year'] as const;

/** Net spending in groups. Refunds and cashback are taken off, transfers and card payments never count. */
export function report(engine: Engine, range: DateRange, by: (typeof REPORT_BY)[number]): Json {
  const { data } = engine;
  const money = (minor: number): string => toInput(minor, engine.currency);
  const total = engine.total(range);
  const groups = new Map<string, { net: number; count: number }>();
  const add = (name: string, net: number, count = 1): void => {
    const group = groups.get(name) ?? { net: 0, count: 0 };
    groups.set(name, { net: group.net + net, count: group.count + count });
  };
  if (by === 'category' || by === 'subcategory')
    for (const line of engine.byCategory(range, undefined, by === 'category'))
      add(line.id === null ? 'Uncategorized' : data.categoryPath(line.id), line.net, line.count);
  else
    for (const { event, signed } of engine.impacts(range)) {
      if (signed === null) continue;
      const date = localDate(when(event), engine.zone);
      const name =
        by === 'month'
          ? date.slice(0, 7)
          : by === 'year'
            ? date.slice(0, 4)
            : by === 'account'
              ? (data.source.get(event.entries[0]?.payment_source_id ?? '')?.name ?? 'Account')
              : (data.platform.get(data.effectiveExpense(event)?.platform_id ?? '')?.name ?? 'No merchant');
      add(name, signed);
    }
  const timed = by === 'month' || by === 'year';
  const rows = [...groups].sort(([a, x], [b, y]) => (timed ? (a < b ? -1 : 1) : y.net - x.net));
  return full({
    from: range.from,
    to: range.to,
    currency: engine.currency,
    net_spending: money(total.net),
    spent: money(total.charges),
    refunds_and_cashback: money(total.credits),
    without_value_in_this_currency: total.incomplete || null,
    groups: rows.slice(0, 200).map(([name, group]) => ({ name, net: money(group.net), transactions: group.count })),
    more_groups: rows.length > 200 ? rows.length - 200 : null,
  });
}

export const lastMonth = (today: string): DateRange => monthOf(addDays(monthOf(today).from, -1));
