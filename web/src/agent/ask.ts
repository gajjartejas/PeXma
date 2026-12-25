import { z } from 'zod';
import * as M from '../db/model.js';
import { LedgerError } from '../ledger/core.js';
import { allocate, lineTotal, toInput } from '../money.js';
import { balanceEffect, type Engine, isLive } from '../reporting/engine.js';
import { when } from '../reporting/snapshot.js';
import { addDays, bounds, type DateRange, daysBetween, localDate, now } from '../time.js';
import { amountOf, compact } from './names.js';
import { date, money, necessity } from './rows.js';

/**
 * Questions about the ledger: which payments they are about, how much of each counts, and in what groups. Searching,
 * reports and changes to many transactions all understand the same filter.
 */

type Json = Readonly<Record<string, unknown>>;
const keys = <T extends string>(labels: Readonly<Record<T, string>>) => Object.keys(labels) as [T, ...T[]];
const some = z.union([z.string().trim().min(1).max(200), z.array(z.string().trim().min(1).max(200)).min(1).max(50)]);
const oneOrMore = <T extends z.ZodType>(schema: T) => z.union([schema, z.array(schema).min(1).max(20)]);

const about = {
  text: some
    .optional()
    .describe(
      'Words that must all be in the title, notes, reference, merchant, items or category. Of a list, one phrase is enough.',
    ),
  account: some.optional().describe('ID, name, last digits, or a type such as CREDIT_CARD or PPF'),
  category: some.optional().describe('ID, name or path, with those beneath it. Of a split purchase only that share counts.'),
  merchant: some.optional().describe('ID or name. "amazon*" is every merchant with amazon in its name.'),
  payment_method: some.optional(),
  type: oneOrMore(z.enum(keys(M.TX_TYPE))).optional(),
  item: some.optional().describe('Part of the name or brand of an item. Of an order only the share of those items counts.'),
};
export const filter = z.strictObject({
  from: date.optional(),
  to: date.optional(),
  ...about,
  exclude: z.strictObject(about).optional().describe('Leaves out what matches any of these'),
  direction: z.enum(['in', 'out']).optional().describe('Seen from the account asked for, or from any'),
  necessity: oneOrMore(necessity).optional(),
  subscription: z.boolean().optional(),
  status: z.enum(keys(M.TX_STATUS)).optional().describe('Pending and posted when left out'),
  min_amount: money.optional(),
  max_amount: money.optional(),
  uncategorized: z.boolean().optional(),
  without_merchant: z.boolean().optional(),
  without_documents: z.boolean().optional(),
});
export type Ask = z.output<typeof filter>;
type About = NonNullable<Ask['exclude']>;

export const GROUP_BY = [
  'category',
  'subcategory',
  'merchant',
  'payee',
  'item',
  'account',
  'other_account',
  'payment_method',
  'type',
  'necessity',
  'subscription',
  'weekday',
  'month',
  'quarter',
  'year',
  'financial_year',
] as const;
export type GroupBy = (typeof GROUP_BY)[number];
const TIMED: ReadonlySet<GroupBy> = new Set(['month', 'quarter', 'year', 'financial_year']);
export const COUNTING = ['spending', 'money_out', 'money_in'] as const;
export type Counting = (typeof COUNTING)[number];

const fail = (message: string): never => {
  throw new LedgerError(message);
};
const listOf = <T>(value: T | readonly T[] | undefined): readonly T[] =>
  value === undefined ? [] : Array.isArray(value) ? value : [value as T];

// Text ---------------------------------------------------------------------------------------------------------------------------

const plain = (text: string): string =>
  ` ${text
    .normalize('NFKC')
    .toLowerCase()
    .replace(/[^\p{L}\p{N}\p{M}]+/gu, ' ')
    .trim()} `;

/**
 * Every word must appear. A short word has to start one, so that "ola" is not found in "chocolate". A longer one is also
 * found where the text writes it apart, such as "airfiber" in "Air Fiber".
 */
function says(text: string, phrase: string): boolean {
  let joined: string | null = null;
  return phrase.split(/\s+/).every((word) => {
    const wanted = plain(word).trim();
    if (wanted === '') return true;
    if (wanted.length <= 3) return text.includes(` ${wanted}`);
    if (text.includes(wanted)) return true;
    if (wanted.length < 5) return false;
    joined ??= text.replaceAll(' ', '');
    return joined.includes(wanted.replaceAll(' ', ''));
  });
}
const saysOne = (text: string, phrases: readonly string[]): boolean => phrases.some((phrase) => says(text, phrase));

/** What a payment is about. The account is part of that only for money between two of them: a card may be named after a shop. */
function textOf({ data }: Engine, event: M.Tx): string {
  const expense = data.effectiveExpense(event);
  return plain(
    [
      event.description,
      event.notes,
      event.external_transaction_id,
      event.type !== 'PURCHASE' && event.type !== 'OTHER' && M.TX_TYPE[event.type],
      expense?.title,
      expense?.description,
      data.platform.get(expense?.platform_id ?? '')?.name,
      ...(expense?.lines ?? []).flatMap((line) => {
        const item = data.item.get(line.item_id);
        return [item?.name, item?.company];
      }),
      ...[...event.allocations.map((row) => row.category_id), ...event.labels].map((id) => data.categoryPath(id)),
      ...(event.entries.length > 1 ? event.entries.map((entry) => data.source.get(entry.payment_source_id)?.name) : []),
    ]
      .filter(Boolean)
      .join(' | '),
  );
}

// Names --------------------------------------------------------------------------------------------------------------------------

/** For reading, a name may fit several records, and closed ones count: they hold the past. The answer lists what was meant. */
export class Finder {
  constructor(private readonly engine: Engine) {}

  accounts(refs: readonly string[]): ReadonlySet<string> {
    const { sources } = this.engine.data;
    return this.all(refs, (ref) => {
      const text = compact(ref);
      const digits = /(\d{4})\D*$/.exec(ref)?.[1];
      const type = keys(M.SOURCE_TYPE).find((key) =>
        [key, M.SOURCE_TYPE[key], M.SOURCE_TYPE_PLURAL[key]].some((name) => compact(name) === text),
      );
      return (
        first(
          sources.filter((row) => row.id === ref),
          sources.filter((row) => compact(row.name) === text),
          sources.filter((row) => row.type === type),
          sources.filter((row) => digits !== undefined && row.masked_number?.endsWith(digits)),
          sources.filter((row) => text !== '' && compact(row.name).includes(text)),
        ) ?? fail(`No account matches "${ref}". There are: ${sample(sources)}`)
      );
    });
  }

  merchants(refs: readonly string[]): ReadonlySet<string> {
    const { platforms } = this.engine.data;
    return this.all(refs, (ref) => {
      const text = compact(ref);
      const part = platforms.filter((row) => text !== '' && compact(row.name).includes(text));
      return (
        first(
          platforms.filter((row) => row.id === ref),
          ref.includes('*') ? part : platforms.filter((row) => compact(row.name) === text),
          part,
        ) ?? fail(`There is no merchant "${ref}". Use text to look in titles and notes.`)
      );
    });
  }

  categories(refs: readonly string[]): ReadonlySet<string> {
    const { data } = this.engine;
    const found = this.all(refs, (ref) => {
      const path = ref.split(/\s*[>›/]\s*/).map(compact);
      const last = path.at(-1) ?? '';
      const at = (row: M.CategoryRow, same: (name: string, part: string) => boolean): boolean => {
        const line = [row, ...data.ancestors(row.id)].map((one) => compact(one.name));
        return path.every((_, index) => same(line[index] ?? '', path[path.length - 1 - index] ?? ''));
      };
      return (
        first(
          data.categories.filter((row) => row.id === ref),
          data.categories.filter((row) => at(row, (name, part) => name === part)),
          data.categories.filter((row) => last.length >= 3 && at(row, (name, part) => name.includes(part))),
        ) ?? fail(`There is no category "${ref}". There are: ${sample(data.categories)}. Or use text.`)
      );
    });
    return new Set([...found].flatMap((id) => [...data.withDescendants(id)]));
  }

  methods(refs: readonly string[]): ReadonlySet<string> {
    const { methods } = this.engine.data;
    return this.all(refs, (ref) => {
      const text = compact(ref);
      return (
        first(
          methods.filter((row) => row.id === ref),
          methods.filter((row) => compact(row.name) === text || compact(M.METHOD_TYPE[row.type]) === text),
          methods.filter((row) => text !== '' && compact(row.name).includes(text)),
        ) ?? fail(`There is no payment method "${ref}". There are: ${sample(methods)}`)
      );
    });
  }

  private all(refs: readonly string[], find: (ref: string) => readonly { readonly id: string }[]): ReadonlySet<string> {
    return new Set(refs.flatMap((ref) => find(ref).map((row) => row.id)));
  }
}
const first = <T>(...lists: readonly (readonly T[])[]): readonly T[] | undefined => lists.find((list) => list.length > 0);
const sample = (rows: readonly { readonly name: string }[]): string =>
  rows
    .slice(0, 60)
    .map((row) => row.name)
    .join(', ');

// Filtering ----------------------------------------------------------------------------------------------------------------------

interface Side {
  readonly text: readonly string[];
  readonly items: readonly string[];
  readonly types: ReadonlySet<M.TxType>;
  readonly accounts: ReadonlySet<string>;
  readonly categories: ReadonlySet<string>;
  readonly merchants: ReadonlySet<string>;
  readonly methods: ReadonlySet<string>;
}
/** A part of a payment, with what it was for. The weights divide the amount. */
interface Piece {
  readonly category: string | null;
  readonly item: string | null;
  readonly weight: number;
}
export interface Match {
  readonly event: M.Tx;
  readonly pieces: readonly Piece[];
  /** Whether the filter took every piece. */
  readonly whole: boolean;
  readonly kept: ReadonlySet<Piece>;
}

export const isUncategorized = (event: M.Tx): boolean =>
  ['PURCHASE', 'REFUND'].includes(event.type) && isLive(event) && event.allocations.length === 0 && event.labels.length === 0;

export class Question {
  private readonly want: Side;
  private readonly not: Side;
  private readonly min: number | null;
  private readonly max: number | null;
  private readonly refunds = new Map<string, string | null>();
  private names: { readonly id: string; readonly name: string }[] | null = null;

  constructor(
    readonly engine: Engine,
    private readonly ask: Ask,
    private readonly groups: readonly GroupBy[] = [],
  ) {
    if (ask.from && ask.to && ask.from > ask.to) fail('The period ends before it starts');
    const finder = new Finder(engine);
    const side = (from: About): Side => ({
      text: listOf(from.text),
      items: listOf(from.item),
      types: new Set(listOf(from.type)),
      accounts: finder.accounts(listOf(from.account)),
      categories: finder.categories(listOf(from.category)),
      merchants: finder.merchants(listOf(from.merchant)),
      methods: finder.methods(listOf(from.payment_method)),
    });
    this.want = side(ask);
    this.not = side(ask.exclude ?? {});
    const limit = (value: Ask['min_amount']) =>
      value === undefined ? null : amountOf(value, engine.currency, { allowZero: true });
    this.min = limit(ask.min_amount);
    this.max = limit(ask.max_amount);
  }

  /** Transactions that match everything asked, newest first. Cancelled ones only when asked for. */
  matches(range: Pick<Ask, 'from' | 'to'> = this.ask): Match[] {
    const { data, zone } = this.engine;
    const [start] = range.from ? bounds({ from: range.from, to: range.from }, zone) : [''];
    const end = range.to ? bounds({ from: range.to, to: range.to }, zone)[1] : '9999';
    const found: Match[] = [];
    for (const event of range.from || range.to ? data.eventsBetween(start, end) : data.events) {
      const match = this.fits(event) ? this.divide(event) : null;
      if (match) found.push(match);
    }
    return found;
  }

  private fits(event: M.Tx): boolean {
    const { ask, want, not, engine } = this;
    const { data } = engine;
    if (ask.status ? event.status !== ask.status : !isLive(event)) return false;
    if ((want.types.size > 0 && !want.types.has(event.type)) || not.types.has(event.type)) return false;

    const { entries } = event;
    const mine = want.accounts.size > 0 ? entries.filter((entry) => want.accounts.has(entry.payment_source_id)) : entries;
    if (want.accounts.size > 0 && mine.length === 0) return false;
    if (entries.some((entry) => not.accounts.has(entry.payment_source_id))) return false;
    if (ask.direction && !mine.some((entry) => (entry.direction === 'DEBIT') === (ask.direction === 'out'))) return false;
    const method = (wanted: ReadonlySet<string>) => entries.some((entry) => wanted.has(entry.payment_method_id ?? ''));
    if ((want.methods.size > 0 && !method(want.methods)) || method(not.methods)) return false;

    const amount = engine.amountIn(event) ?? event.amount_minor;
    if ((this.min !== null && amount < this.min) || (this.max !== null && amount > this.max)) return false;

    const own = data.expense.get(event.expense_id ?? '');
    const expense = data.effectiveExpense(event); // A refund and cashback go with the purchase that they are for.
    const merchant = this.merchantOf(event) ?? '';
    if ((want.merchants.size > 0 && !want.merchants.has(merchant)) || not.merchants.has(merchant)) return false;
    if (ask.without_merchant && (event.type !== 'PURCHASE' || own?.platform_id)) return false;
    if (ask.subscription !== undefined && (expense?.is_subscription === 1) !== ask.subscription) return false;
    if (ask.necessity && !(expense?.necessity && listOf(ask.necessity).includes(expense.necessity))) return false;
    if (ask.uncategorized && !isUncategorized(event)) return false;
    if (ask.without_documents && event.attachmentIds.length + (own?.attachmentIds.length ?? 0) > 0) return false;

    if (want.text.length + not.text.length === 0) return true;
    const text = textOf(engine, event);
    return (want.text.length === 0 || saysOne(text, want.text)) && !saysOne(text, not.text);
  }

  /** A refund that is not linked to a purchase, such as of a part of it, still names the merchant on its line. */
  private merchantOf(event: M.Tx): string | null {
    const { data } = this.engine;
    const known = data.effectiveExpense(event)?.platform_id;
    if (known || event.type !== 'REFUND') return known ?? null;
    let found = this.refunds.get(event.id);
    if (found === undefined) {
      this.names ??= data.platforms
        .map((row) => ({ id: row.id, name: compact(row.name) }))
        .filter((row) => row.name.length >= 4)
        .sort((a, b) => b.name.length - a.name.length);
      const line = compact(`${event.description ?? ''} ${event.notes ?? ''}`);
      found = this.names.find((row) => line.includes(row.name))?.id ?? null;
      this.refunds.set(event.id, found);
    }
    return found;
  }

  private divide(event: M.Tx): Match | null {
    const { want, not, engine } = this;
    const byItem = want.items.length + not.items.length > 0 || this.groups.includes('item');
    const pieces = byItem ? this.items(event) : this.shares(event);
    const labels = new Set(event.allocations.length === 0 ? event.labels : []);
    const inside = (wanted: ReadonlySet<string>, id: string | null) =>
      (id !== null && wanted.has(id)) || [...labels].some((label) => wanted.has(label));
    const kept = new Set(
      pieces.filter((piece) => {
        if (want.categories.size > 0 && !inside(want.categories, piece.category)) return false;
        if (not.categories.size > 0 && inside(not.categories, piece.category)) return false;
        if (!byItem) return true;
        const item = engine.data.item.get(piece.item ?? '');
        const name = plain(item ? `${item.name} | ${item.company ?? ''}` : engine.row(event).title);
        return (want.items.length === 0 || saysOne(name, want.items)) && !saysOne(name, not.items);
      }),
    );
    return kept.size === 0 ? null : { event, pieces, kept, whole: kept.size === pieces.length };
  }

  /** The categories of a payment, in the currency of the ledger where that is known. */
  private shares(event: M.Tx): Piece[] {
    const inCurrency = (currency: string) => event.allocations.filter((row) => row.currency === currency);
    const own = inCurrency(this.engine.currency);
    const rows = own.length > 0 ? own : inCurrency(event.currency);
    return rows.length === 0
      ? [{ category: null, item: null, weight: 1 }]
      : rows.map((row) => ({ category: row.category_id, item: null, weight: row.amount_minor }));
  }

  /** The items of an order. A refund of exactly one item is for that one. Otherwise it is shared like the order. */
  private items(event: M.Tx): Piece[] {
    const { data } = this.engine;
    const [share] = this.shares(event);
    const lines = (data.effectiveExpense(event)?.lines ?? []).map((line) => ({
      category: data.item.get(line.item_id)?.categoryIds[0] ?? share?.category ?? null,
      item: line.item_id,
      weight: lineTotal(line.quantity, line.unit_price_minor, line.discount_minor) ?? 0,
    }));
    if (lines.length === 0 || lines.every((line) => line.weight === 0)) return this.shares(event);
    const exact = event.type === 'REFUND' ? lines.filter((line) => line.weight === event.amount_minor) : [];
    return exact.length === 1 ? exact : lines;
  }

  // Counting -----------------------------------------------------------------------------------------------------------------------

  /** How much of a payment counts: null when its value is not known, undefined when it is not of this kind. */
  private amount(event: M.Tx, counting: Counting): number | null | undefined {
    if (event.status !== 'POSTED') return undefined;
    if (counting === 'spending') return this.engine.impact(event)?.signed;
    const { currency } = this.engine;
    const entries = this.entries(event, counting);
    if (entries.length === 0) return undefined;
    if (entries.every((entry) => entry.currency === currency)) return entries.reduce((sum, entry) => sum + entry.amount_minor, 0);
    return this.engine.amountIn(event);
  }
  private entries(event: M.Tx, counting: Counting): readonly M.Entry[] {
    const { accounts } = this.want;
    return event.entries.filter(
      (entry) =>
        (accounts.size === 0 || accounts.has(entry.payment_source_id)) &&
        (counting === 'spending' || (entry.direction === 'DEBIT') === (counting === 'money_out')),
    );
  }

  /** The amount of each piece that was asked for. */
  private counted(match: Match, amount: number): (readonly [Piece, number])[] {
    const { pieces, kept } = match;
    if (pieces.length === 1) return pieces.map((piece) => [piece, amount] as const);
    const parts = allocate(
      Math.abs(amount),
      pieces.map((piece) => [piece.item ?? piece.category ?? '', piece.weight] as const),
    );
    return pieces.flatMap((piece, index) =>
      kept.has(piece) ? [[piece, (parts[index]?.[1] ?? 0) * Math.sign(amount)] as const] : [],
    );
  }

  sum(matches: readonly Match[], counting: Counting) {
    const total = { net: 0, plus: 0, minus: 0, count: 0, unknown: 0 };
    for (const match of matches) {
      const amount = this.amount(match.event, counting);
      if (amount === undefined) continue;
      total.count++;
      if (amount === null) {
        total.unknown++;
        continue;
      }
      const mine = match.whole ? amount : this.counted(match, amount).reduce((sum, [, share]) => sum + share, 0);
      total.net += mine;
      if (mine >= 0) total.plus += mine;
      else total.minus -= mine;
    }
    return total;
  }

  /** What only a part of a payment comes to, in its own currency. Null when all of it was asked for. */
  part(match: Match): string | null {
    if (match.whole) return null;
    const { amount_minor: amount, currency } = match.event;
    return toInput(
      this.counted(match, amount).reduce((sum, [, share]) => sum + share, 0),
      currency,
    );
  }

  /** Not posted yet, so in no total. */
  pending(matches: readonly Match[]): Json | null {
    const rows = matches.filter(({ event }) => event.status === 'PENDING');
    if (rows.length === 0) return null;
    const sum = rows.reduce((total, { event }) => total + (this.engine.amountIn(event) ?? 0), 0);
    return { transactions: rows.length, amount: toInput(sum, this.engine.currency) };
  }

  // Groups -------------------------------------------------------------------------------------------------------------------------

  group(matches: readonly Match[], counting: Counting, by: GroupBy, across?: GroupBy) {
    const groups = new Map<string, { sum: number; count: number; across: Map<string, number> }>();
    for (const match of matches) {
      const amount = this.amount(match.event, counting);
      if (amount === undefined || amount === null) continue;
      const seen = new Set<string>();
      for (const [piece, share] of this.counted(match, amount)) {
        const name = this.nameOf(by, match.event, piece, counting);
        const group = groups.get(name) ?? { sum: 0, count: 0, across: new Map<string, number>() };
        group.sum += share;
        if (!seen.has(name)) group.count++;
        seen.add(name);
        if (across) {
          const column = this.nameOf(across, match.event, piece, counting);
          group.across.set(column, (group.across.get(column) ?? 0) + share);
        }
        groups.set(name, group);
      }
    }
    return groups;
  }

  private nameOf(by: GroupBy, event: M.Tx, piece: Piece, counting: Counting): string {
    const { engine } = this;
    const { data } = engine;
    const expense = data.effectiveExpense(event);
    const merchant = data.platform.get(this.merchantOf(event) ?? '')?.name;
    const mine = this.entries(event, counting);
    const accounts = (entries: readonly M.Entry[], none: string): string =>
      [...new Set(entries.map((entry) => data.source.get(entry.payment_source_id)?.name ?? 'Account'))].join(' → ') || none;
    const others = event.entries.filter((entry) => !mine.includes(entry));
    const category = piece.category ?? (event.allocations.length === 0 ? event.labels[0] : undefined);
    switch (by) {
      case 'category':
        return category === undefined ? 'Uncategorized' : data.categoryPath(engine.topLevel(category));
      case 'subcategory':
        return category === undefined ? 'Uncategorized' : data.categoryPath(category);
      case 'merchant':
        return merchant ?? 'No merchant';
      case 'payee':
        return merchant ?? (others.length > 0 ? accounts(others, '') : engine.row(event).title);
      case 'item':
        return data.item.get(piece.item ?? '')?.name ?? 'No items listed';
      case 'account':
        return accounts(counting === 'spending' ? mine.slice(0, 1) : mine, 'No account');
      case 'other_account':
        return accounts(others, 'None');
      case 'payment_method':
        return data.method.get(mine[0]?.payment_method_id ?? '')?.name ?? 'Unknown';
      case 'type':
        return M.TX_TYPE[event.type];
      case 'necessity':
        return expense?.necessity ? M.NECESSITY[expense.necessity] : 'Not set';
      case 'subscription':
        return expense?.is_subscription === 1 ? 'Subscription' : 'Not a subscription';
      default:
        return periodOf(by, localDate(when(event), engine.zone));
    }
  }

  /** What the names in the filter stood for, so that nobody counts the wrong thing without noticing. */
  meant(): Json | null {
    const { data } = this.engine;
    const { want, not } = this;
    const list = (ids: ReadonlySet<string>, name: (id: string) => string | undefined) =>
      ids.size === 0 ? undefined : [...ids].map(name).slice(0, 40);
    const side = (one: Side) => ({
      accounts: list(one.accounts, (id) => data.source.get(id)?.name),
      merchants: list(one.merchants, (id) => data.platform.get(id)?.name),
      categories: list(one.categories, (id) => data.categoryPath(id)),
      payment_methods: list(one.methods, (id) => data.method.get(id)?.name),
    });
    const named = [...want.merchants, ...not.merchants].map((id) => compact(data.platform.get(id)?.name ?? ''));
    const similar = data.platforms
      .filter((row) => !want.merchants.has(row.id) && !not.merchants.has(row.id))
      .filter((row) => named.some((name) => name.length >= 3 && compact(row.name).startsWith(name)))
      .map((row) => row.name)
      .slice(0, 20);
    const filled = (row: Json): Json | undefined => (Object.values(row).some(Boolean) ? row : undefined);
    return (
      filled({
        ...side(want),
        excluded: filled(side(not)),
        similar_merchants_not_meant: similar.length > 0 ? similar : undefined,
      }) ?? null
    );
  }
}

const WEEKDAYS = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];
function periodOf(by: GroupBy, day: string): string {
  const [year = 0, month = 1] = day.split('-').map(Number);
  switch (by) {
    case 'weekday':
      return WEEKDAYS[new Date(`${day}T00:00:00Z`).getUTCDay()] ?? '';
    case 'month':
      return day.slice(0, 7);
    case 'quarter':
      return `${year}-Q${Math.ceil(month / 3)}`;
    case 'financial_year': {
      const start = month >= 4 ? year : year - 1;
      return `${start}-${String((start + 1) % 100).padStart(2, '0')}`;
    }
    default:
      return day.slice(0, 4);
  }
}

// Reports ------------------------------------------------------------------------------------------------------------------------

export interface ReportAsk {
  readonly ask: Ask;
  readonly by: GroupBy;
  readonly across?: GroupBy | undefined;
  readonly compare?: DateRange | undefined;
  readonly counting: Counting;
  readonly limit: number;
}

/** Totals in groups. Counted as on the screens: refunds and cashback are taken off, and own transfers are not spending. */
export function report(engine: Engine, { ask, by, across, compare, counting, limit }: ReportAsk): Json {
  const question = new Question(engine, ask, across ? [by, across] : [by]);
  const { data, currency, zone } = engine;
  const text = (minor: number): string => toInput(minor, currency);
  const [newest, oldest] = [data.events[0], data.events.at(-1)];
  const range: DateRange = {
    from: ask.from ?? (oldest ? localDate(when(oldest), zone) : localDate(now(), zone)),
    to: ask.to ?? (newest ? localDate(when(newest), zone) : localDate(now(), zone)),
  };
  if (compare && compare.from > compare.to) fail('The period to compare with ends before it starts');

  const matches = question.matches(range);
  const total = question.sum(matches, counting);
  const groups = question.group(matches, counting, by, across);
  const earlier = compare ? question.matches(compare) : [];
  const before = compare ? question.group(earlier, counting, by) : null;
  const totalBefore = compare ? question.sum(earlier, counting) : null;
  const value = counting === 'spending' ? 'net' : 'amount';

  const rows = [...new Set([...groups.keys(), ...(before?.keys() ?? [])])].map((name) => {
    const group = groups.get(name);
    const [sum, old] = [group?.sum ?? 0, before?.get(name)?.sum ?? 0];
    return { name, sum, old, change: sum - old, count: group?.count ?? 0, across: group?.across };
  });
  rows.sort((a, b) =>
    TIMED.has(by)
      ? a.name < b.name
        ? -1
        : 1
      : before
        ? b.change - a.change || b.sum - a.sum
        : b.sum - a.sum || (a.name < b.name ? -1 : 1),
  );
  const columns = across ? [...new Set(rows.flatMap((row) => [...(row.across?.keys() ?? [])]))].sort() : [];
  const share = (sum: number) => (total.net > 0 && sum > 0 && !TIMED.has(by) ? { share: percent(sum, total.net) } : {});
  const changed = (sum: number, old: number) => ({
    before: text(old),
    change: text(sum - old),
    ...(old > 0 && { change_percent: percent(sum - old, old) }),
  });

  const about = full({
    ...range,
    currency,
    counting,
    filter_meant: question.meant(),
    ...(counting === 'spending'
      ? { net_spending: text(total.net), spent: text(total.plus), refunds_and_cashback: text(total.minus) }
      : { [counting]: text(total.net) }),
    transactions: total.count,
    ...(compare && totalBefore && { compared_with: compare, ...changed(total.net, totalBefore.net) }),
    pending_not_counted: question.pending(matches),
    without_value_in_this_currency: total.unknown || null,
    note: compare ? lengths(range, compare, localDate(now(), zone)) : null,
    more_groups: rows.length > limit ? rows.length - limit : null,
  });
  return {
    ...about,
    groups: rows.slice(0, limit).map((row) => ({
      name: row.name,
      [value]: text(row.sum),
      ...share(row.sum),
      transactions: row.count,
      ...(before && changed(row.sum, row.old)),
      ...(across && {
        [`by_${across}`]: Object.fromEntries(columns.map((column) => [column, text(row.across?.get(column) ?? 0)])),
      }),
    })),
  };
}

/** What accounts held at the end of days. One pass over the ledger serves all of them. */
export function balancesAt(engine: Engine, dates: readonly string[], accounts: ReadonlySet<string> | null): Json {
  const { data, zone, currency } = engine;
  const days = [...new Set(dates)].sort();
  const ends = days.map((day) => bounds({ from: day, to: day }, zone)[1]);
  const sources = data.sources.filter((row) => accounts === null || accounts.has(row.id));
  const changes = new Map(sources.map((row) => [row.id, days.map(() => 0)]));
  for (const event of data.events) {
    if (event.status !== 'POSTED') continue;
    const at = ends.findIndex((end) => when(event) < end);
    if (at < 0) continue;
    for (const entry of event.entries) {
      const source = data.source.get(entry.payment_source_id);
      const row = changes.get(entry.payment_source_id);
      if (source && row) row[at] = (row[at] ?? 0) + balanceEffect(source, entry.direction, entry.amount_minor);
    }
  }
  const together = days.map(() => 0);
  const rows = sources.map((source) => {
    let balance = source.opening_balance_minor;
    const held = days.map((day, index) => {
      balance += changes.get(source.id)?.[index] ?? 0;
      if (source.currency === currency)
        together[index] = (together[index] ?? 0) + (source.balance_kind === 'ASSET' ? balance : -balance);
      return [day, toInput(balance, source.currency)] as const;
    });
    return full({
      account: source.name,
      type: source.type,
      currency: source.currency === currency ? null : source.currency,
      [source.balance_kind === 'LIABILITY' ? 'amount_owed' : 'balance']: Object.fromEntries(held),
    });
  });
  return {
    currency,
    accounts: rows,
    together_less_what_is_owed: Object.fromEntries(days.map((day, index) => [day, toInput(together[index] ?? 0, currency)])),
  };
}

const percent = (part: number, whole: number): string => `${Math.round((part / whole) * 1000) / 10}%`;

/** A year that is not over yet looks cheaper than the one before. */
function lengths(range: DateRange, compare: DateRange, today: string): string | null {
  const days = ({ from, to }: DateRange): number =>
    Math.max(0, daysBetween(from, to > today ? addDays(today, 1) : addDays(to, 1)));
  const [mine, other] = [days(range), days(compare)];
  return Math.abs(mine - other) > 3
    ? `The first period has ${mine} days so far and the other ${other}. Compare periods of the same length for a fair answer.`
    : null;
}

export const full = (row: Json): Json =>
  Object.fromEntries(
    Object.entries(row).filter(
      ([, value]) => value !== null && value !== undefined && !(Array.isArray(value) && value.length === 0),
    ),
  );
