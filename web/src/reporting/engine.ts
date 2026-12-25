import * as M from '../db/model.js';
import { allocate, compare, type Share } from '../money.js';
import { addDays, addMonths, bounds, type DateRange, daysBetween, type LocalDate, localDate, weeksIn } from '../time.js';
import { newest, type RecordIcon, type Snapshot, when } from './snapshot.js';

export { when } from './snapshot.js';

export const QUICK = { all: 'All', needs: 'Needs', wants: 'Wants', subscriptions: 'Subscriptions' } as const;
export type Quick = keyof typeof QUICK;

/** Choices in a group match any; groups must all match. Account and method must match on the same entry. */
export interface Filter {
  readonly quick: Quick;
  readonly categories: ReadonlySet<string>;
  readonly accounts: ReadonlySet<string>;
  readonly methods: ReadonlySet<string>;
}
export const NO_FILTER: Filter = { quick: 'all', categories: new Set(), accounts: new Set(), methods: new Set() };

/** One posted event's effect on spending. The amount is null while a conversion is missing. */
export interface Impact {
  readonly event: M.Tx;
  readonly sign: 1 | -1;
  readonly signed: number | null;
}
export type SignedShare = readonly [categoryId: string | null, signed: number];

export interface Total {
  readonly net: number;
  readonly charges: number;
  readonly credits: number;
  readonly purchases: number;
  readonly incomplete: number;
  readonly count: number;
}
export interface CategoryLine {
  readonly id: string | null;
  readonly name: string;
  readonly net: number;
  readonly count: number;
}
export interface MethodLine {
  readonly sourceId: string;
  readonly methodId: string | null;
  readonly net: number;
  readonly count: number;
}

export interface ActivityRow {
  readonly event: M.Tx;
  readonly title: string;
  readonly subtitle: string;
  readonly date: LocalDate;
  readonly movement: 'out' | 'in' | 'between';
  readonly impact: Impact | null;
  readonly expenseId: string | null;
  /** What stands for a purchase. Null for other events and when neither the merchant nor the category has an icon. */
  readonly icon: RecordIcon | null;
}

export interface LinkedEvent {
  readonly event: M.Tx;
  readonly link: M.Link;
  readonly label: string;
  readonly effect: number | null;
}
export interface ExpenseSummary {
  readonly expense: M.Expense;
  readonly purchases: readonly M.Tx[];
  readonly currency: string;
  readonly paid: number;
  readonly pendingPaid: number;
  readonly corrections: number;
  readonly charges: number;
  readonly cashback: number;
  readonly pendingCashback: number;
  readonly takenBack: number;
  readonly refunds: number;
  readonly netCost: number;
  readonly linked: readonly LinkedEvent[];
  readonly incomplete: boolean;
}
export interface BudgetStatus {
  readonly budget: M.BudgetRow;
  readonly period: DateRange;
  readonly spent: number;
  readonly incomplete: number;
  readonly lines: readonly { readonly impact: Impact; readonly share: number | null }[];
}

export const isLive = (event: Pick<M.Tx, 'status'>): boolean => event.status === 'POSTED' || event.status === 'PENDING';

/** Statement direction of a one-sided event; undefined for transfers and repayments, which have both. */
export function directionOf(event: M.Tx): M.Direction | undefined {
  const [first] = event.entries;
  return first && event.entries.every((entry) => entry.direction === first.direction) ? first.direction : undefined;
}

/** The shared rules for what counts as spending, when, and in which category. Mirrors SpendingEngine.kt. */
export class Engine {
  constructor(
    readonly data: Snapshot,
    readonly currency: string = data.currency,
    readonly zone: string = data.zone,
  ) {}

  private sign(event: M.Tx): 1 | -1 | null {
    const direction = directionOf(event);
    if (!direction) return null;
    const sign = direction === 'DEBIT' ? 1 : -1;
    switch (event.type) {
      case 'PURCHASE':
      case 'TAX':
      case 'BANK_FEE':
      case 'FOREX_FEE':
      case 'CASHBACK':
      case 'REFUND':
      case 'REVERSAL':
        return sign;
      case 'INTEREST': // Interest charged is a cost. Interest earned is income, outside spending.
        return direction === 'DEBIT' ? 1 : null;
      case 'ADJUSTMENT': {
        const link = this.data.linksFrom.get(event.id)?.find((row) => row.type === 'ADJUSTMENT_OF');
        const target = link && this.data.event.get(link.target_transaction_id);
        return target && target.type !== 'ADJUSTMENT' && this.sign(target) !== null ? sign : null;
      }
      default:
        return null;
    }
  }

  /** The amount in a currency: as paid, as billed to the account, or a saved value. Null when none is known. */
  amountIn(event: M.Tx, currency = this.currency): number | null {
    if (event.currency === currency) return event.amount_minor;
    const billed = event.entries.filter((entry) => entry.currency === currency);
    if (billed.length > 0) return billed.reduce((sum, entry) => sum + entry.amount_minor, 0);
    return event.valuations.find((row) => row.budget_currency === currency && row.status === 'SAVED')?.equivalent_minor ?? null;
  }

  impact(event: M.Tx): Impact | null {
    if (event.status !== 'POSTED') return null;
    const sign = this.sign(event);
    if (sign === null) return null;
    const amount = this.amountIn(event);
    return { event, sign, signed: amount === null ? null : amount * sign };
  }

  /** Category shares that add up to the signed amount. Money without a category is under null. */
  shares(impact: Impact): SignedShare[] {
    if (impact.signed === null) return [];
    const amount = Math.abs(impact.signed);
    const own = impact.event.allocations.filter((row) => row.currency === this.currency);
    const base = (own.length > 0 ? own : impact.event.allocations.filter((row) => row.currency === impact.event.currency)).map(
      (row): Share => [row.category_id, row.amount_minor],
    );
    if (base.length === 0) return [[null, impact.signed]];
    const sum = base.reduce((total, [, share]) => total + share, 0);
    return (sum === amount ? base : allocate(amount, base)).map(([id, share]) => [id, share * impact.sign]);
  }

  // Filtering ------------------------------------------------------------------------------------------------------------

  private expand(categories: ReadonlySet<string>): Set<string> {
    return new Set([...categories].flatMap((id) => [...this.data.withDescendants(id)]));
  }

  private matcher(filter: Filter): (event: M.Tx) => boolean {
    if (filter.quick === 'all' && filter.categories.size + filter.accounts.size + filter.methods.size === 0) return () => true;
    const wanted = this.expand(filter.categories);
    return (event) => {
      const expense = this.data.effectiveExpense(event);
      if (filter.quick === 'subscriptions' && expense?.is_subscription !== 1) return false;
      if (filter.quick === 'needs' || filter.quick === 'wants') {
        const necessity = expense?.necessity ?? null;
        if (necessity === null || (necessity === 'ESSENTIAL' || necessity === 'IMPORTANT') !== (filter.quick === 'needs'))
          return false;
      }
      if (filter.accounts.size > 0 || filter.methods.size > 0) {
        const entry = event.entries.some(
          (row) =>
            (filter.accounts.size === 0 || filter.accounts.has(row.payment_source_id)) &&
            (filter.methods.size === 0 || (row.payment_method_id !== null && filter.methods.has(row.payment_method_id))),
        );
        if (!entry) return false;
      }
      if (wanted.size === 0) return true;
      const purchase = this.data.relatedPurchase(event.id);
      const categories = [
        ...event.allocations.map((row) => row.category_id),
        ...event.labels,
        ...(expense?.categoryIds ?? []),
        ...(purchase ? [...purchase.allocations.map((row) => row.category_id), ...purchase.labels] : []),
      ];
      return categories.some((id) => wanted.has(id));
    };
  }

  /** Archived events, and events of archived expenses, leave browsing but stay in every total. */
  isHidden(event: M.Tx): boolean {
    return event.archived_at !== null || (this.data.effectiveExpense(event)?.archived_at ?? null) !== null;
  }

  // Totals ---------------------------------------------------------------------------------------------------------------

  impacts(range: DateRange, filter: Filter = NO_FILTER): Impact[] {
    const [start, end] = bounds(range, this.zone);
    const matches = this.matcher(filter);
    const impacts: Impact[] = [];
    for (const event of this.data.eventsBetween(start, end)) {
      const impact = matches(event) ? this.impact(event) : null;
      if (impact) impacts.push(impact);
    }
    return impacts;
  }

  total(range: DateRange, filter: Filter = NO_FILTER): Total {
    const impacts = this.impacts(range, filter);
    const wanted = filter.categories.size > 0 ? this.expand(filter.categories) : null;
    let net = 0;
    let charges = 0;
    let credits = 0;
    let purchases = 0;
    let incomplete = 0;
    for (const impact of impacts) {
      if (impact.signed === null) {
        incomplete++;
        continue;
      }
      const signed =
        wanted === null
          ? impact.signed
          : this.shares(impact).reduce((sum, [id, share]) => sum + (id !== null && wanted.has(id) ? share : 0), 0);
      net += signed;
      if (signed >= 0) charges += signed;
      else credits -= signed;
      if (impact.event.type === 'PURCHASE' && signed > 0) purchases += signed;
    }
    return { net, charges, credits, purchases, incomplete, count: impacts.length };
  }

  byCategory(range: DateRange, filter: Filter = NO_FILTER, topLevelOnly = true): CategoryLine[] {
    const wanted = filter.categories.size > 0 ? this.expand(filter.categories) : null;
    const lines = new Map<string | null, { net: number; count: number }>();
    for (const impact of this.impacts(range, filter)) {
      for (const [id, share] of this.shares(impact)) {
        if (wanted !== null && (id === null || !wanted.has(id))) continue;
        const key = id !== null && topLevelOnly ? this.topLevel(id) : id;
        const line = lines.get(key) ?? { net: 0, count: 0 };
        lines.set(key, { net: line.net + share, count: line.count + 1 });
      }
    }
    return [...lines].map(([id, line]) => ({ id, name: this.data.categoryName(id), ...line })).sort((a, b) => b.net - a.net);
  }

  topLevel(categoryId: string): string {
    return this.data.ancestors(categoryId).at(-1)?.id ?? categoryId;
  }

  byWeek(range: DateRange, filter: Filter = NO_FILTER): { readonly range: DateRange; readonly total: Total }[] {
    return weeksIn(range).map((week) => ({ range: week, total: this.total(week, filter) }));
  }

  byMethod(range: DateRange, filter: Filter = NO_FILTER): MethodLine[] {
    const lines = new Map<string, MethodLine>();
    for (const { event, signed } of this.impacts(range, filter)) {
      const [entry] = event.entries;
      if (signed === null || !entry) continue;
      const key = `${entry.payment_source_id} ${entry.payment_method_id}`;
      const line = lines.get(key);
      lines.set(key, {
        sourceId: entry.payment_source_id,
        methodId: entry.payment_method_id,
        net: (line?.net ?? 0) + signed,
        count: (line?.count ?? 0) + 1,
      });
    }
    return [...lines.values()].sort((a, b) => b.net - a.net);
  }

  // Activity -------------------------------------------------------------------------------------------------------------

  /** Posted and pending events in a range, newest first. Turn those to show into rows with {@link row}. */
  activity(range: DateRange, filter: Filter = NO_FILTER): M.Tx[] {
    const [start, end] = bounds(range, this.zone);
    const matches = this.matcher(filter);
    return this.data.eventsBetween(start, end).filter((event) => isLive(event) && !this.isHidden(event) && matches(event));
  }

  /** Every word must appear somewhere in the event, its purchase, items, merchant or accounts. */
  search(query: string, limit = 100): ActivityRow[] {
    const words = query.toLowerCase().split(/\s+/).filter(Boolean);
    if (words.length === 0) return [];
    const found: ActivityRow[] = [];
    for (const event of this.data.events) {
      if (found.length === limit) break;
      if (!isLive(event) || this.isHidden(event)) continue;
      const text = this.searchText(event);
      if (words.every((word) => text.includes(word))) found.push(this.row(event));
    }
    return found;
  }

  private searchText(event: M.Tx): string {
    const expense = this.data.effectiveExpense(event);
    const items = expense?.lines.map((line) => this.data.item.get(line.item_id)) ?? [];
    return [
      event.description,
      event.notes,
      event.external_transaction_id,
      M.TX_TYPE[event.type],
      expense?.title,
      expense?.description,
      expense?.platform_id ? this.data.platform.get(expense.platform_id)?.name : null,
      ...items.flatMap((item) => [item?.name, item?.company]),
      ...event.entries.flatMap((entry) => [
        this.data.source.get(entry.payment_source_id)?.name,
        entry.payment_method_id && this.data.method.get(entry.payment_method_id)?.name,
      ]),
    ]
      .filter(Boolean)
      .join(' ')
      .toLowerCase();
  }

  row(event: M.Tx): ActivityRow {
    const expense = this.data.effectiveExpense(event);
    const related = this.data.relatedPurchase(event.id);
    const purchase = related && related.id !== event.id ? related : undefined;
    const accounts = event.entries
      .map((entry) => {
        const name = this.data.source.get(entry.payment_source_id)?.name ?? 'Account';
        const method = entry.payment_method_id === null ? undefined : this.data.method.get(entry.payment_method_id);
        return method && method.type !== 'UNKNOWN' && event.entries.length === 1 ? `${name} · ${method.name}` : name;
      })
      .join(' → ');
    const linkedTo = purchase && `for ${this.data.effectiveExpense(purchase)?.title ?? purchase.description ?? 'purchase'}`;
    const merchant =
      event.type === 'PURCHASE' && expense?.platform_id ? this.data.platform.get(expense.platform_id)?.name : undefined;
    const titles: Partial<Record<M.TxType, string>> = {
      PURCHASE: expense?.title ?? event.description ?? 'Purchase',
      CASHBACK: 'Cashback',
      REFUND: 'Refund',
      ADJUSTMENT: 'Payment correction',
      ...(purchase && { REVERSAL: 'Cashback taken back' }),
    };
    const direction = directionOf(event);
    return {
      event,
      title: titles[event.type] ?? event.description ?? M.TX_TYPE[event.type],
      subtitle: [linkedTo ?? merchant, accounts].filter(Boolean).join(' · '),
      date: localDate(when(event), this.zone),
      movement: direction === 'DEBIT' ? 'out' : direction === 'CREDIT' ? 'in' : 'between',
      impact: this.impact(event),
      expenseId: expense?.id ?? null,
      icon: event.type === 'PURCHASE' ? this.data.iconOfExpense(expense, event.allocations[0]?.category_id) : null,
    };
  }

  // Expense details --------------------------------------------------------------------------------------------------------

  expenseSummary(expenseId: string): ExpenseSummary | undefined {
    const expense = this.data.expense.get(expenseId);
    if (!expense) return undefined;
    const purchases = (this.data.eventsByExpense.get(expenseId) ?? []).filter((event) => event.type === 'PURCHASE');
    const currency = purchases[0]?.currency ?? this.currency;
    const sums = {
      paid: 0,
      pendingPaid: 0,
      corrections: 0,
      charges: 0,
      cashback: 0,
      pendingCashback: 0,
      takenBack: 0,
      refunds: 0,
    };
    let incomplete = false;
    const linked: LinkedEvent[] = [];
    const amount = (event: M.Tx): number => {
      const value = this.amountIn(event, currency);
      if (value === null) incomplete = true;
      return value ?? 0;
    };
    const add = (event: M.Tx, link: M.Link, label: string, effect: number | null): void => {
      linked.push({
        event,
        link,
        label: event.status === 'POSTED' ? label : `${label} · ${M.TX_STATUS[event.status].toLowerCase()}`,
        effect,
      });
    };
    for (const purchase of purchases) {
      if (purchase.status === 'POSTED') sums.paid += amount(purchase);
      else if (purchase.status === 'PENDING') sums.pendingPaid += amount(purchase);
      for (const link of this.data.linksTo.get(purchase.id) ?? []) {
        const event = this.data.event.get(link.source_transaction_id);
        if (!event) continue;
        if (!isLive(event)) {
          add(event, link, M.TX_TYPE[event.type], null);
          continue;
        }
        const value = amount(event);
        const posted = event.status === 'POSTED' ? value : 0;
        switch (link.type) {
          case 'CASHBACK_FOR':
            if (event.status === 'POSTED') sums.cashback += value;
            else sums.pendingCashback += value;
            add(event, link, 'Cashback received', -posted);
            for (const back of this.data.linksTo.get(event.id) ?? []) {
              const reversal = this.data.event.get(back.source_transaction_id);
              if (back.type !== 'REVERSAL_OF' || !reversal || !isLive(reversal)) continue;
              const taken = reversal.status === 'POSTED' ? amount(reversal) : 0;
              sums.takenBack += taken;
              add(reversal, back, 'Cashback taken back', taken);
            }
            break;
          case 'REFUND_OF':
            sums.refunds += posted;
            add(event, link, 'Refund', -posted);
            break;
          case 'ADJUSTMENT_OF': {
            const signed = directionOf(event) === 'DEBIT' ? posted : -posted;
            sums.corrections += signed;
            add(event, link, 'Payment correction', signed);
            break;
          }
          case 'FEE_FOR':
          case 'TAX_ON':
            sums.charges += posted;
            add(event, link, link.type === 'FEE_FOR' ? 'Fee' : 'Tax', posted);
            break;
          default:
            add(event, link, M.LINK_TYPE[link.type], null);
        }
      }
    }
    const netCost = sums.paid + sums.corrections + sums.charges - sums.cashback + sums.takenBack - sums.refunds;
    linked.sort((a, b) => compare(when(a.event), when(b.event)));
    return { expense, purchases, currency, ...sums, netCost, linked, incomplete };
  }

  /** The purchase amount after posted corrections, and what refunds have not yet returned. */
  paidFor(purchase: M.Tx): { readonly paid: number; readonly refundable: number } {
    let paid = purchase.amount_minor;
    let refunded = 0;
    for (const link of this.data.linksTo.get(purchase.id) ?? []) {
      const event = this.data.event.get(link.source_transaction_id);
      if (!event || !isLive(event)) continue;
      if (link.type === 'ADJUSTMENT_OF' && event.status === 'POSTED')
        paid += (directionOf(event) === 'DEBIT' ? 1 : -1) * event.amount_minor;
      if (link.type === 'REFUND_OF') refunded += event.amount_minor;
    }
    return { paid, refundable: Math.max(0, paid - refunded) };
  }

  /** How much of a reward has not been taken back. */
  reversible(cashback: M.Tx): number {
    return (this.data.linksTo.get(cashback.id) ?? []).reduce((left, link) => {
      const event = link.type === 'REVERSAL_OF' ? this.data.event.get(link.source_transaction_id) : undefined;
      return event && isLive(event) ? left - event.amount_minor : left;
    }, cashback.amount_minor);
  }

  // Budgets and conversions ------------------------------------------------------------------------------------------------

  budgetStatus(budget: M.BudgetRow, on: LocalDate): BudgetStatus {
    const engine = new Engine(this.data, budget.currency, budget.time_zone);
    const period = budgetPeriod(budget, on);
    const wanted = budget.category_id === null ? null : this.data.withDescendants(budget.category_id);
    const lines = engine.impacts(period).flatMap((impact) => {
      if (wanted === null) return [{ impact, share: impact.signed }];
      if (impact.signed === null)
        return impact.event.allocations.some((row) => wanted.has(row.category_id)) ? [{ impact, share: null }] : [];
      const mine = engine.shares(impact).filter(([id]) => id !== null && wanted.has(id));
      return mine.length === 0 ? [] : [{ impact, share: mine.reduce((sum, [, share]) => sum + share, 0) }];
    });
    return {
      budget,
      period,
      spent: lines.reduce((sum, line) => sum + (line.share ?? 0), 0),
      incomplete: lines.filter((line) => line.share === null).length,
      lines: lines.sort((a, b) => newest(a.impact.event, b.impact.event)),
    };
  }

  /**
   * Payments recorded for a schedule. Each payment is an expense of its own, so they are recognised by the title and
   * merchant they share with the schedule's template.
   */
  paymentsFor(schedule: M.RecurringRow): M.Tx[] {
    const template = this.data.expense.get(schedule.expense_id);
    const same = (expense: M.Expense | undefined): boolean =>
      expense !== undefined &&
      template !== undefined &&
      expense.title.trim().toLowerCase() === template.title.trim().toLowerCase() &&
      expense.platform_id === template.platform_id;
    return this.data.events
      .filter((event) => event.type === 'PURCHASE' && isLive(event) && event.expense_id !== null)
      .filter((event) => event.expense_id === schedule.expense_id || same(this.data.expense.get(event.expense_id ?? '')));
  }

  /** The reporting currency, then those of active budgets. */
  valuationCurrencies(): string[] {
    return [
      ...new Set([
        this.currency,
        ...this.data.budgets.filter((row) => row.is_active === 1 && row.archived_at === null).map((row) => row.currency),
      ]),
    ];
  }

  pendingConversions(currency = this.currency): M.Tx[] {
    return this.data.events.filter(
      (event) => event.status === 'POSTED' && this.sign(event) !== null && this.amountIn(event, currency) === null,
    );
  }

  /** Opening balance plus the entries posted by a moment, with the signs of the account_balance view. */
  balanceAt(source: M.Source, at: string): number {
    let balance = source.opening_balance_minor;
    for (const event of this.data.events) {
      if (event.status !== 'POSTED' || when(event) > at) continue;
      for (const entry of event.entries) {
        if (entry.payment_source_id === source.id) balance += balanceEffect(source, entry.direction, entry.amount_minor);
      }
    }
    return balance;
  }
}

export const balanceEffect = (source: M.SourceRow, direction: M.Direction, amount: number): number =>
  (source.balance_kind === 'ASSET') === (direction === 'CREDIT') ? amount : -amount;

/** The period holding a date, counted from the budget's start and clipped to its end. */
export function budgetPeriod(budget: M.BudgetRow, on: LocalDate): DateRange {
  const { start_date: start, end_date: end } = budget;
  const date = on < start ? start : end !== null && on > end ? end : on;
  let from = start;
  let to: LocalDate;
  if (budget.period === 'CUSTOM') to = end ?? start;
  else if (budget.period === 'WEEKLY') {
    from = addDays(start, Math.floor(daysBetween(start, date) / 7) * 7);
    to = addDays(from, 6);
  } else {
    const months = { MONTHLY: 1, QUARTERLY: 3, YEARLY: 12 }[budget.period];
    while (addMonths(from, months) <= date) from = addMonths(from, months);
    to = addDays(addMonths(from, months), -1);
  }
  return { from, to: end !== null && to > end ? (end > from ? end : from) : to };
}
