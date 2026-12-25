import type { Request } from 'express';
import * as M from '../db/model.js';
import type { Posting } from '../ledger/core.js';
import { type Classification, newId } from '../ledger/core.js';
import { compare, formatMoney } from '../money.js';
import type { ActivityRow, Engine, Total } from '../reporting/engine.js';
import { formatDay, instantFor, localDate } from '../time.js';
import { type Content, type Html, html } from '../views/html.js';
import type { Icon } from '../views/icons.js';
import { icon } from '../views/icons.js';
import type { View } from '../views/layout.js';
import * as ui from '../views/ui.js';
import type { Fields } from '../web/fields.js';
import { notFound, param } from '../web/http.js';
import { recordBadge } from './recordIcon.js';

/** Pieces shared by several pages. */

export const TX_ICON: Readonly<Record<M.TxType, Icon>> = {
  PURCHASE: 'bag',
  CASHBACK: 'gift',
  TAX: 'percent',
  BANK_FEE: 'bank',
  FOREX_FEE: 'bank',
  REFUND: 'undo',
  REVERSAL: 'undo',
  TRANSFER: 'swap',
  PAYMENT: 'card',
  INTEREST: 'percent',
  ADJUSTMENT: 'edit',
  INVESTMENT: 'chart',
  WITHDRAWAL: 'cash',
  DEPOSIT: 'cash',
  OTHER: 'receipt',
};
export const SOURCE_ICON: Readonly<Record<M.SourceType, Icon>> = {
  CREDIT_CARD: 'card',
  BANK_ACCOUNT: 'bank',
  CASH: 'cash',
  DIGITAL_WALLET: 'wallet',
  INVESTMENT_ACCOUNT: 'chart',
  PPF: 'shield',
  OTHER: 'wallet',
};

/** Finds a record by the ID in the address, or answers "not found". */
export const record = <T>(map: ReadonlyMap<string, T>, req: Request, what: string, name = 'id'): T =>
  map.get(param(req, name)) ?? notFound(what);

export const plural = (count: number, one: string, many = `${one}s`): string => `${count} ${count === 1 ? one : many}`;
export const byName = <T extends { readonly name: string }>(rows: readonly T[]): T[] =>
  [...rows].sort((a, b) => compare(a.name.toLowerCase(), b.name.toLowerCase()));

export const eventHref = (
  event: Pick<M.Tx, 'id' | 'type' | 'expense_id'>,
  expenseId: string | null = event.expense_id,
): string => (event.type === 'PURCHASE' && expenseId !== null ? `/expenses/${expenseId}` : `/transactions/${event.id}`);

/** Money out is plain, money in is "+" in the credit color, and the label says what it was. */
export function activityRow(row: ActivityRow, showDate = false): Html {
  const { event, movement } = row;
  const pending = event.status === 'PENDING';
  const labels: Partial<Record<M.TxType, string>> = {
    PURCHASE: 'Paid',
    CASHBACK: 'Cashback',
    REFUND: 'Refund',
    TRANSFER: 'Transfer',
    PAYMENT: 'Repayment',
  };
  return ui.row({
    title: row.title,
    sub: [showDate && formatDay(row.date), row.subtitle].filter(Boolean).join(' · '),
    icon: TX_ICON[event.type],
    badge: row.icon && recordBadge(row.icon, TX_ICON[event.type]),
    href: eventHref(event, row.expenseId),
    amount: formatMoney(event.amount_minor, event.currency, movement === 'in' ? 'always' : 'negative'),
    note: pending ? 'Pending' : (labels[event.type] ?? (movement === 'in' ? 'Credit' : 'Debit')),
    tone: pending || movement === 'between' ? 'muted' : movement === 'in' ? 'credit' : null,
  });
}

const PART = 100;
const MOST = 2_000;

/** The first part of a long list, and a link that shows more of it, so a page stays light however long the list is. */
export function part<T>(req: Request, rows: readonly T[]): { readonly shown: readonly T[]; readonly more: Html | false } {
  const wanted = Math.trunc(Number(req.query['show'])) || PART;
  const count = Math.min(MOST, Math.max(PART, wanted));
  if (rows.length <= count) return { shown: rows, more: false };
  const next = new URLSearchParams(
    Object.entries(req.query).flatMap(([key, value]) =>
      typeof value === 'string' && key !== 'show' ? [[key, value] as [string, string]] : [],
    ),
  );
  next.set('show', String(count + PART * 2));
  return {
    shown: rows.slice(0, count),
    more:
      count < MOST
        ? html`<p class="note">Showing ${count} of ${rows.length}. ${ui.link(`${req.path}?${next}`, 'Show more')}</p>`
        : html`<p class="note">Showing ${count} of ${rows.length}. Search or choose other dates to find the rest.</p>`,
  };
}

export const activityList = (rows: readonly ActivityRow[], showDate = false): Html =>
  ui.group(...rows.map((row) => activityRow(row, showDate)));

export const incompleteNote = (count: number, currency: string): Html =>
  html`<p class="note">${icon('info')} Incomplete: ${count === 1 ? '1 posting has' : `${count} postings have`} no value in ${currency} yet. The figure above is the known subtotal. ${ui.link('/conversions', 'Add missing values')}</p>`;

export const netSpending = (total: Total, currency: string, label = 'Net spending'): Html =>
  ui.summary(
    label,
    formatMoney(total.net, currency),
    ui.figures(
      ui.figure('Spent', formatMoney(total.charges, currency)),
      ui.figure('Cashback and refunds', formatMoney(-total.credits, currency)),
    ),
    total.incomplete > 0 && incompleteNote(total.incomplete, currency),
  );

export const rangeFields = (view: View, back: string): Html =>
  html`<a class="pair range" href="/range?back=${encodeURIComponent(back)}" aria-label="Choose dates">${(
    [
      ['From', view.range.from],
      ['To', view.range.to],
    ] as const
  ).map(([label, date]) => html`<span class="f"><span>${label}</span><span class="value">${formatDay(date)}</span></span>`)}</a>`;

// Choices ----------------------------------------------------------------------------------------------------------------

export const usable = (source: M.SourceRow): boolean => source.archived_at === null && source.status !== 'CLOSED';

export const accountOptions = (engine: Engine, accepts: (source: M.Source) => boolean = () => true): ui.Option[] =>
  byName(engine.data.sources.filter((source) => usable(source) && accepts(source))).map((source) => [
    source.id,
    `${ui.sourceName(source)} · ${source.currency}`,
  ]);

export const methodOptions = (engine: Engine): ui.Option[] => [
  ['', 'Not recorded'],
  ...byName(engine.data.methods.filter((row) => row.archived_at === null && row.type !== 'UNKNOWN')).map(
    (row): ui.Option => [row.id, row.name],
  ),
];

/** Categories in use, by their full path, keeping an archived one that is already chosen. */
export const categoryOptions = (
  engine: Engine,
  none: string | null = 'Not set',
  keep: readonly string[] = [],
  accepts: (row: M.CategoryRow) => boolean = (row) => row.type === 'EXPENSE',
): ui.Option[] => [
  ...(none === null ? [] : [['', none] as const]),
  ...engine.data.categories
    .filter((row) => (row.archived_at === null && accepts(row)) || keep.includes(row.id))
    .map((row): ui.Option => [row.id, engine.data.categoryPath(row.id)])
    .sort(([, a], [, b]) => compare(a.toLowerCase(), b.toLowerCase())),
];

export const merchantOptions = (engine: Engine, keep: string | null = null): ui.Option[] => [
  ['', 'Not set'],
  ['new', 'New merchant…'],
  ...byName(engine.data.platforms.filter((row) => row.archived_at === null || row.id === keep)).map(
    (row): ui.Option => [row.id, row.name],
  ),
];

export const NO_ACCOUNT: Html = ui.empty(
  'wallet',
  'Add an account first',
  'Every payment comes from an account, card or wallet that you own.',
  ui.buttonLink('/accounts/new', 'Add source'),
);

// Repeated groups of fields ----------------------------------------------------------------------------------------------

/** Whether the bank has completed it, and when. Pending amounts count nowhere until they post. */
export const postingFields = (v: Fields): Html =>
  html`${ui.chips(v, 'status', 'Status', [
    ['POSTED', 'Posted'],
    ['PENDING', 'Pending'],
  ])}${ui.field(v, 'date', 'Date', { type: 'date', required: true })}`;

export const postingValues = (view: { readonly today: string }): { readonly status: string; readonly date: string } => ({
  status: 'POSTED',
  date: view.today,
});

export const readPosting = (fields: Fields, engine: Engine): Posting => ({
  at: instantFor(fields.date('date'), engine.zone),
  posted: fields.choice('status', { POSTED: 'Posted', PENDING: 'Pending' }) === 'POSTED',
});

export const merchantFields = (v: Fields, engine: Engine): Html =>
  html`${ui.select(v, 'platformId', 'Merchant', merchantOptions(engine, v.optional('platformId')), { redraw: true })}${
    v.text('platformId') === 'new' && ui.field(v, 'merchant', 'Merchant name', { required: true })
  }${ui.hidden('newPlatformId', v.text('newPlatformId') || newId())}`;

export const readMerchant = (fields: Fields): { platformId: string | null; newPlatform: { id: string; name: string } | null } =>
  fields.text('platformId') === 'new'
    ? {
        platformId: null,
        newPlatform: { id: fields.id('newPlatformId'), name: fields.required('merchant', 'Enter the merchant’s name') },
      }
    : { platformId: fields.optional('platformId'), newPlatform: null };

const NOT_SET: ui.Option = ['', 'Not set'];

/** Need or want, how often, and whether it was planned. Optional for an expense, required for an item. */
export const classificationFields = (v: Fields, required = false, prefix = ''): Html =>
  ui.pair(
    ui.select(v, `${prefix}necessity`, 'Necessity', [...(required ? [] : [NOT_SET]), ...ui.optionsOf(M.NECESSITY)]),
    ui.select(v, `${prefix}predictability`, 'Planning', ui.optionsOf(M.PREDICTABILITY)),
    ui.select(v, `${prefix}frequency`, 'Frequency', ui.optionsOf(M.FREQUENCY)),
  );

export const classificationValues = (row: M.ClassificationColumns<null> | null, prefix = '') => ({
  [`${prefix}necessity`]: row?.necessity ?? '',
  [`${prefix}predictability`]: row?.predictability ?? 'PLANNED',
  [`${prefix}frequency`]: row?.frequency ?? 'ONE_TIME',
});

export const readClassification = (fields: Fields, prefix = ''): Classification | null =>
  fields.text(`${prefix}necessity`) === ''
    ? null
    : {
        necessity: fields.choice(`${prefix}necessity`, M.NECESSITY),
        predictability: fields.choice(`${prefix}predictability`, M.PREDICTABILITY),
        frequency: fields.choice(`${prefix}frequency`, M.FREQUENCY),
      };

const YES_NO: readonly ui.Option[] = [NOT_SET, ['1', 'Yes'], ['0', 'No']];
export const yesNo = (v: Fields, name: string, label: string): Html => ui.select(v, name, label, YES_NO);
export const readYesNo = (fields: Fields, name: string): boolean | null =>
  fields.text(name) === '' ? null : fields.text(name) === '1';
export const yesNoValue = (value: number | null): string => (value === null ? '' : String(value));
export const yesNoText = (value: number | null): string => (value === null ? 'Not set' : value === 1 ? 'Yes' : 'No');

export const formError = (v: Fields): Content => v.error?.field === null && ui.banner(v.error.message, 'error');
export const dayOf = (engine: Engine, instant: string): string => formatDay(localDate(instant, engine.zone));
