import type { Router } from 'express';
import * as M from '../db/model.js';
import { formatMoney } from '../money.js';
import type { Engine } from '../reporting/engine.js';
import { formatDateTime, formatDay, isDate } from '../time.js';
import { type Html, html } from '../views/html.js';
import { page } from '../views/layout.js';
import * as ui from '../views/ui.js';
import { query, type Web } from '../web/http.js';
import { plural } from './common.js';

const ENTITY_LABEL: Readonly<Record<string, string>> = {
  [M.ENTITY.expense]: 'Expense',
  [M.ENTITY.transaction]: 'Transaction',
  [M.ENTITY.source]: 'Account',
  [M.ENTITY.method]: 'Payment method',
  [M.ENTITY.category]: 'Category',
  [M.ENTITY.platform]: 'Merchant',
  [M.ENTITY.item]: 'Item',
  [M.ENTITY.budget]: 'Budget',
  [M.ENTITY.recurring]: 'Schedule',
  [M.ENTITY.snapshot]: 'Snapshot',
  [M.ENTITY.attachment]: 'Attachment',
  TransactionRelationship: 'Link',
};
const KEY_LABEL: Readonly<Record<string, string>> = {
  amountPaidMinor: 'Amount paid',
  equivalentMinor: 'Saved equivalent',
  parentId: 'Parent',
  platformId: 'Merchant',
  sourceId: 'Account',
  methodId: 'Paid via',
  categoryId: 'Category',
  source: 'From',
  target: 'To',
  correctionId: 'Correction',
  billDay: 'Statement day',
  valuationStatus: 'Value',
  attachmentAdded: 'Attachment added',
  attachmentRemoved: 'Attachment removed',
};
const VALUE_LABELS: readonly Readonly<Record<string, string>>[] = [
  M.TX_STATUS,
  M.TX_TYPE,
  M.LINK_TYPE,
  M.DIRECTION,
  M.NECESSITY,
  M.PREDICTABILITY,
  M.FREQUENCY,
  M.EXPENSE_STATUS,
  M.RECURRING_STATUS,
  M.SOURCE_TYPE,
  M.METHOD_TYPE,
  M.CATEGORY_TYPE,
  M.ITEM_TYPE,
  M.SOURCE_STATUS,
  M.BUDGET_PERIOD,
];

const keyLabel = (key: string): string => {
  const text = key
    .replace(/(Minor|Id)$/, '')
    .replace(/([a-z])([A-Z])/g, '$1 $2')
    .toLowerCase();
  return KEY_LABEL[key] ?? text.charAt(0).toUpperCase() + text.slice(1);
};

type Json = string | number | boolean | null | Json[] | { [key: string]: Json };
const isObject = (value: Json): value is { [key: string]: Json } =>
  typeof value === 'object' && value !== null && !Array.isArray(value);
const parse = (text: string | null): Json => {
  try {
    return text === null ? null : (JSON.parse(text) as Json);
  } catch {
    return null;
  }
};

/** Turns the saved before and after values of a change into readable lines. */
class Reader {
  constructor(private readonly engine: Engine) {}

  record(type: string, id: string): { readonly name: string; readonly href: string | null } | null {
    const { data } = this.engine;
    const found = (name: string | undefined, href: string | null) => (name === undefined ? null : { name, href });
    switch (type) {
      case M.ENTITY.expense:
        return found(data.expense.get(id)?.title, `/expenses/${id}`);
      case M.ENTITY.transaction:
        return found(this.event(id), `/transactions/${id}`);
      case M.ENTITY.source:
        return found(data.source.get(id)?.name, `/accounts/${id}`);
      case M.ENTITY.method:
        return found(data.method.get(id)?.name, `/methods/${id}/edit`);
      case M.ENTITY.category:
        return found(data.category.has(id) ? data.categoryPath(id) : undefined, `/categories/${id}/edit`);
      case M.ENTITY.platform:
        return found(data.platform.get(id)?.name, `/merchants/${id}/edit`);
      case M.ENTITY.item:
        return found(data.item.get(id)?.name, `/items/${id}`);
      case M.ENTITY.budget:
        return found(data.budgets.find((row) => row.id === id)?.name, `/budgets/${id}`);
      case M.ENTITY.recurring:
        return found(data.expense.get(data.recurring.find((row) => row.id === id)?.expense_id ?? '')?.title, `/recurring/${id}`);
      case M.ENTITY.attachment:
        return found(data.attachment.get(id)?.file_name, `/attachments/${id}`);
      default:
        return null;
    }
  }

  private event(id: string): string | undefined {
    const event = this.engine.data.event.get(id);
    return event && `${M.TX_TYPE[event.type]} ${formatMoney(event.amount_minor, event.currency)}`;
  }

  private value(key: string, value: Json, currency: string | null): string {
    if (value === null || value === '') return 'None';
    if (typeof value === 'boolean') return value ? 'Yes' : 'No';
    if (typeof value === 'number') return key.endsWith('Minor') && currency ? formatMoney(value, currency) : String(value);
    if (Array.isArray(value))
      return value.length === 0 ? 'None' : value.map((item) => this.value(key, item, currency)).join('; ');
    if (isObject(value)) {
      const own = typeof value['currency'] === 'string' ? value['currency'] : currency;
      return Object.entries(value)
        .filter(([name]) => name !== 'linkId' && name !== 'currency')
        .map(([name, item]) => this.value(name, item, own))
        .join(' ');
    }
    const { data } = this.engine;
    if (key === 'categoryId' || key === 'parentId')
      return data.category.has(value) ? data.categoryPath(value) : 'Deleted category';
    if (key === 'categories')
      return value
        .split(',')
        .map((id) => data.category.get(id)?.name ?? 'Deleted category')
        .join(', ');
    if (key === 'sourceId') return data.source.get(value)?.name ?? 'Deleted account';
    if (key === 'methodId') return data.method.get(value)?.name ?? 'Deleted method';
    if (key === 'platformId') return data.platform.get(value)?.name ?? 'Deleted merchant';
    if (key === 'expenseId') return data.expense.get(value)?.title ?? 'Deleted expense';
    if (key === 'source' || key === 'target' || key === 'correctionId') return this.event(value) ?? 'Deleted transaction';
    if (key === 'attachmentRemoved') return data.attachment.get(value)?.file_name ?? 'File';
    if (/(Date|At)$/.test(key))
      return isDate(value) ? formatDay(value) : Number.isNaN(Date.parse(value)) ? value : formatDateTime(value, this.engine.zone);
    if (/^[0-9a-f]{8}-[0-9a-f-]{27}$/.test(value)) return 'Another record';
    return VALUE_LABELS.find((labels) => Object.hasOwn(labels, value))?.[value] ?? value;
  }

  changes(row: M.AuditRow): { readonly label: string; readonly before: string | null; readonly after: string | null }[] {
    const before = parse(row.previous_data);
    const after = parse(row.new_data);
    if (before === null && after === null) return [];
    const fallback =
      row.entity_type === M.ENTITY.transaction
        ? this.engine.data.event.get(row.entity_id)?.currency
        : this.engine.data.source.get(row.entity_id)?.currency;
    const old = before !== null && isObject(before) ? before : null;
    const fresh = after !== null && isObject(after) ? after : null;
    if (!old && !fresh) {
      return [
        {
          label: 'Value',
          before: before === null ? null : this.value('value', before, fallback ?? null),
          after: after === null ? null : this.value('value', after, fallback ?? null),
        },
      ];
    }
    const currencyOf = (side: typeof old): string =>
      ([side?.['currency'], fresh?.['currency'], old?.['currency'], fallback].find(
        (code) => typeof code === 'string',
      ) as string) ?? this.engine.currency;
    return [...new Set([...Object.keys(fresh ?? {}), ...Object.keys(old ?? {})])]
      .filter((key) => key !== 'linkId' && key !== 'currency')
      .map((key) => ({
        label: keyLabel(key),
        before: old && key in old ? this.value(key, old[key] ?? null, currencyOf(old)) : null,
        after: fresh && key in fresh ? this.value(key, fresh[key] ?? null, currencyOf(fresh)) : null,
      }))
      .filter((line) => line.before !== line.after);
  }
}

export function historyRoutes(web: Web, router: Router): void {
  const PAGE = 60;
  /** An expense also gathers its transactions and whatever is linked to them, so its story reads as one. */
  const related = (engine: Engine, type: string, id: string): string[] => {
    const ids = new Set([id]);
    if (type !== M.ENTITY.expense) return [id];
    const queue = (engine.data.eventsByExpense.get(id) ?? []).map((event) => event.id);
    for (const next of queue) {
      if (ids.has(next)) continue;
      ids.add(next);
      for (const link of engine.data.linksTo.get(next) ?? []) {
        ids.add(link.id);
        queue.push(link.source_transaction_id);
      }
    }
    for (const file of engine.data.attachmentIds('EXPENSE', id)) ids.add(file);
    return [...ids];
  };

  web.get(router, '/history', (view, req) => {
    const { engine } = view;
    const type = query(req, 'type');
    const id = query(req, 'id');
    const skip = Math.max(0, Math.min(100_000, Math.trunc(Number(query(req, 'skip'))) || 0));
    const reader = new Reader(engine);
    const one = id !== '';
    const ids = one ? related(engine, type, id).slice(0, 500) : [];
    const rows = web.context.sql.all<M.AuditRow>(
      `SELECT * FROM audit_log ${one ? `WHERE entity_id IN (${ids.map(() => '?').join(', ')})` : ''} ORDER BY created_at DESC, rowid DESC LIMIT ? OFFSET ?`,
      ...ids,
      PAGE + 1,
      skip,
    );
    // A link is recorded for both of its transactions. Show it once.
    const seen = new Set<string>();
    const shown = rows.slice(0, PAGE).filter((row) => {
      if (!row.action.startsWith('RELATIONSHIP')) return true;
      const key = `${row.action}${row.new_data}${row.previous_data}${row.created_at}`;
      return !seen.has(key) && seen.add(key);
    });
    const subject = one ? reader.record(type, id) : null;
    const entry = (row: M.AuditRow): Html => {
      const target = reader.record(row.entity_type, row.entity_id);
      const lines = reader.changes(row);
      return html`<div class="entry"><div class="between"><b>${ENTITY_LABEL[row.entity_type] ?? 'Record'} ${M.AUDIT_ACTION[row.action].toLowerCase()}</b><small class="muted">${formatDateTime(row.created_at, engine.zone)}</small></div>
${target && target.name !== subject?.name && html`<div>${target.href ? ui.link(target.href, target.name) : target.name}</div>`}${row.description && html`<div class="muted">${row.description}</div>`}
${lines.length > 0 && html`<dl class="changes">${lines.map((line) => html`<div><dt>${line.label}</dt><dd>${line.before !== null && html`<s>${line.before}</s> `}${line.after}</dd></div>`)}</dl>`}</div>`;
    };
    const next = `/history?${new URLSearchParams({ ...(one && { type, id }), skip: String(skip + PAGE) })}`;
    return page(view, {
      title: 'Audit history',
      context: subject ? subject.name : `Every recorded change, newest first · ${engine.zone}`,
      back: subject?.href ?? '/more',
      body: html`${shown.length === 0 ? ui.empty('history', 'No changes recorded', 'Changes appear here as you save them.') : ui.group(...shown.map(entry))}
${rows.length > PAGE && ui.buttonLink(next, `Older changes`, 'plain')}${one && shown.length > 0 && html`<p class="note">${plural(shown.length, 'change')} shown</p>`}`,
    });
  });
}
