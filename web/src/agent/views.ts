import type { Context } from '../context.js';
import * as M from '../db/model.js';
import { compare, toInput } from '../money.js';
import type { Engine } from '../reporting/engine.js';
import { type Snapshot, when } from '../reporting/snapshot.js';
import { type Due, type Rhythm, upcoming } from '../reporting/upcoming.js';
import { addDays, daysBetween, localDate, now } from '../time.js';
import { full } from './ask.js';

/** The ledger as agents read it: names beside IDs, decimal amounts, and nothing that is empty. */

type Json = Readonly<Record<string, unknown>>;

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

/** The largest share first, so that the same payment always reads the same. */
const sharesOf = (data: Snapshot, event: M.Tx): M.Allocation[] =>
  [...event.allocations].sort(
    (a, b) => b.amount_minor - a.amount_minor || compare(data.categoryPath(a.category_id), data.categoryPath(b.category_id)),
  );

const categoryOf = (data: Snapshot, event: M.Tx): string | string[] | null => {
  const ids = event.allocations.length > 0 ? sharesOf(data, event).map((row) => row.category_id) : event.labels;
  const paths = [...new Set(ids)].map((id) => data.categoryPath(id));
  return paths.length > 1 ? paths : (paths[0] ?? null);
};

/** With a part when only some of the payment is what was asked for, such as one item of an order. */
export function transactionView(engine: Engine, event: M.Tx, part: string | null = null): Json {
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
    part_that_matches: part,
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
        ? sharesOf(data, event).map((row) => ({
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
    changes: context.sql
      .all<M.AuditRow>(
        'SELECT * FROM audit_log WHERE entity_id IN (?, ?) ORDER BY created_at DESC, rowid DESC LIMIT 30',
        event.id,
        event.expense_id ?? event.id,
      )
      .map((row) => full({ at: row.created_at, what: M.AUDIT_ACTION[row.action], note: row.description })),
    imported_from: context.imports
      .evidenceOf(event.id)
      .map((row) => ({
        file: context.imports.file(row.file_id)?.name,
        file_id: row.file_id,
        line: row.row_key,
        date: row.date,
      }))
      .sort((a, b) => compare(a.file ?? '', b.file ?? '') || compare(a.line, b.line)),
  });
}

const every = ({ frequency, days }: Rhythm): string => (frequency === 'CUSTOM' ? `Every ${days} days` : M.FREQUENCY[frequency]);

/** What is due, what should have been paid by now, and what only looks so because the statements end before it. */
export function upcomingView(engine: Engine, days: number): Json {
  const { data, zone, currency } = engine;
  const today = localDate(now(), zone);
  const until = addDays(today, days);
  const { dues, stopped, cards } = upcoming(engine, today);
  const view = (row: Due): Json => {
    const expense = data.expense.get(row.last?.expense_id ?? '');
    return full({
      title: row.title,
      merchant: data.platform.get(expense?.platform_id ?? '')?.name,
      category: row.last && categoryOf(data, row.last),
      due: row.due,
      in_days: daysBetween(today, row.due),
      expected: toInput(row.expected, row.currency),
      usually_between: row.between?.map((minor) => toInput(minor, row.currency)),
      currency: row.currency === currency ? null : row.currency,
      repeats: every(row.rhythm),
      account: data.source.get(row.sourceId ?? '')?.name,
      last_paid: row.last && {
        id: row.last.id,
        date: localDate(when(row.last), zone),
        amount: toInput(row.last.amount_minor, row.last.currency),
      },
      payments: row.payments,
      known_from: row.scheduleId === null ? 'earlier payments' : 'schedule',
      schedule_id: row.scheduleId,
    });
  };
  const soon = dues.filter((row) => row.state === 'upcoming' && row.due <= until);
  const overdue = dues.filter((row) => row.state === 'overdue');
  const unknown = dues.filter((row) => row.state === 'unknown');
  const pending = data.events.filter((event) => event.status === 'PENDING');
  const sum = [...overdue, ...soon].reduce((all, row) => all + (row.currency === currency ? row.expected : 0), 0);
  return {
    today,
    until,
    expected_in_all: toInput(sum, currency),
    overdue: overdue.map(view),
    coming: soon.map(view),
    ...full({
      passed_but_statement_missing: unknown.map((row) => ({ ...view(row), ledger_knows_account_until: row.knownUntil })),
      card_bills: cards
        .filter((row) => row.due <= until)
        .map((row) =>
          full({
            account: row.source.name,
            due: row.due,
            in_days: daysBetween(today, row.due),
            left_to_pay: toInput(row.left, row.source.currency),
            statement_of: row.statement,
          }),
        ),
      entered_as_pending: pending.slice(0, 50).map((event) => transactionView(engine, event)),
      maybe_stopped: stopped.slice(0, 20).map(view),
    }),
  };
}
