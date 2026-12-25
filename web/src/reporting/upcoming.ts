import type * as M from '../db/model.js';
import { nextDue } from '../ledger/records.js';
import { CATEGORY } from '../ledger/seed.js';
import { addDays, addMonths, bounds, daysBetween, type LocalDate, localDate } from '../time.js';
import { type Engine, isLive } from './engine.js';
import { when } from './snapshot.js';

/**
 * What will be due: schedules that someone set up, bills that the payments themselves show to be regular, and card bills.
 * All of it is an expectation. Nothing here counts as spending.
 */

export interface Rhythm {
  readonly frequency: M.Frequency;
  /** For CUSTOM, such as the 28 or 84 days of a mobile recharge. */
  readonly days: number | null;
}
export type DueState = 'upcoming' | 'overdue' | 'unknown';
export interface Due {
  readonly scheduleId: string | null;
  readonly title: string;
  /** The latest payment of this kind. */
  readonly last: M.Tx | null;
  readonly payments: number;
  readonly rhythm: Rhythm;
  readonly due: LocalDate;
  /** Unknown: the day has passed, and the ledger holds nothing from that account since, so it may well be paid. */
  readonly state: DueState;
  readonly expected: number;
  /** The least and the most of the latest payments, when they differ. */
  readonly between: readonly [number, number] | null;
  readonly currency: string;
  readonly sourceId: string | null;
  readonly knownUntil: LocalDate | null;
}
export interface CardBill {
  readonly source: M.Source;
  readonly due: LocalDate;
  /** What is left of the last statement, or everything owed when the statement day is not known. */
  readonly left: number;
  readonly statement: LocalDate | null;
}
export interface Upcoming {
  readonly dues: readonly Due[];
  /** Regular once, and then not paid for longer than it should take. */
  readonly stopped: readonly Due[];
  readonly cards: readonly CardBill[];
}

interface Series {
  readonly events: readonly M.Tx[]; // Oldest first, one per day.
  readonly rhythm: Rhythm;
}

const day = (engine: Engine, event: M.Tx): LocalDate => localDate(when(event), engine.zone);
const median = (values: readonly number[]): number => [...values].sort((a, b) => a - b)[Math.floor((values.length - 1) / 2)] ?? 0;

// Rhythm -------------------------------------------------------------------------------------------------------------------------

const every = (days: number): Rhythm => ({ frequency: 'CUSTOM', days });
/** Calendar periods first: where a month and 30 days fit equally well, it is a month. */
const RHYTHMS: readonly Rhythm[] = [
  { frequency: 'MONTHLY', days: null },
  { frequency: 'QUARTERLY', days: null },
  { frequency: 'HALF_YEARLY', days: null },
  { frequency: 'YEARLY', days: null },
  { frequency: 'WEEKLY', days: null },
  ...[14, 28, 56, 61, 70, 84, 90, 180].map(every),
];
export const step = (from: LocalDate, { frequency, days }: Rhythm): LocalDate => nextDue(from, frequency, days);
const lengthOf = (rhythm: Rhythm): number => daysBetween('2026-01-01', step('2026-01-01', rhythm));
/** Bills come a few days early or late, and yearly ones by weeks. */
const slack = (length: number): number => Math.max(3, Math.min(30, Math.round(length * 0.15)));

/** The period that explains the days between payments best, or null when they follow none. One left out here and there is fine. */
function rhythmOf(dates: readonly LocalDate[]): Rhythm | null {
  let best: { rhythm: Rhythm; off: number } | null = null;
  for (const rhythm of RHYTHMS) {
    const allowed = slack(lengthOf(rhythm));
    let off = 0;
    let fits = 0;
    for (let index = 1; index < dates.length; index++) {
      const [before, date] = [dates[index - 1] as LocalDate, dates[index] as LocalDate];
      const error = Math.abs(daysBetween(step(before, rhythm), date));
      off += Math.min(error, allowed * 2);
      if (error <= allowed) fits++;
    }
    const pairs = dates.length - 1;
    if (fits / pairs >= 0.65 && (best === null || off < best.off)) best = { rhythm, off };
  }
  return best?.rhythm ?? null;
}

// Regular payments ---------------------------------------------------------------------------------------------------------------

/** A bill may differ every month. Other payments must cost the same each time, or every favourite restaurant would be a bill. */
const BILL =
  /electric|\bpower\b|energy|\bgas\b|water|recharge|broadband|fib(er|re)\b|insurance|premium|\brent\b|\bemi\b|\bloan\b|\bsip\b|\bdth\b|बिजली|गैस|पानी/i;
/** Words that a statement line may hold for other reasons, as in "PhonePe" and "mobile banking". A title is clearer. */
const BILL_TITLE =
  /prepaid|postpaid|\bmobile\b|internet|wi-?fi|\btv\b|\bphone\b|school|tuition|maintenance|society|municipal|tax\b|subscription/i;

function isBill(engine: Engine, events: readonly M.Tx[]): boolean {
  const { data } = engine;
  const last = events.at(-1);
  if (!last) return false;
  const expense = data.expense.get(last.expense_id ?? '');
  if (expense?.is_subscription === 1) return true;
  const categories = last.allocations.map((row) => row.category_id);
  if (categories.some((id) => id === CATEGORY.BILLS || engine.topLevel(id) === CATEGORY.BILLS)) return true;
  const merchant = data.platform.get(expense?.platform_id ?? '')?.name;
  const title = [expense?.title, last.description, merchant].filter(Boolean).join(' ');
  return BILL.test(`${title} ${last.notes ?? ''}`) || BILL_TITLE.test(title);
}

const steady = (events: readonly M.Tx[]): boolean => {
  const same = events.filter((event, index) => {
    const before = events[index - 1]?.amount_minor;
    return before !== undefined && Math.abs(event.amount_minor - before) <= before * 0.03;
  });
  return same.length / (events.length - 1) >= 0.6;
};

/** Enough to see a habit, and what it was years ago does not matter. */
const RECENT = 36;

function seriesOf(engine: Engine, all: readonly M.Tx[]): Series | null {
  const days = new Map(all.slice(-RECENT).map((event) => [day(engine, event), event]));
  const events = [...days.values()];
  if (events.length < 2) return null;
  const rhythm = rhythmOf([...days.keys()]);
  if (rhythm === null) return null;
  const bill = isBill(engine, events);
  const length = lengthOf(rhythm);
  const enough =
    bill && (length >= 80 || engine.data.expense.get(events.at(-1)?.expense_id ?? '')?.is_subscription === 1) ? 2 : 3;
  if (events.length < enough || (length < 25 && !bill) || !(bill || steady(events))) return null;
  return { events, rhythm };
}

const MONTHS =
  /\b(jan(uary)?|feb(ruary)?|mar(ch)?|apr(il)?|may|june?|july?|aug(ust)?|sept?(ember)?|oct(ober)?|nov(ember)?|dec(ember)?)\b/g;
const titleKey = (title: string): string =>
  title
    .toLowerCase()
    .replace(MONTHS, ' ')
    .replace(/[^\p{L}\p{M}]+/gu, ' ')
    .trim();

/** One merchant can send several bills: a line for the phone and one for the internet, told apart by title or by amount. */
function regular(engine: Engine): Series[] {
  const { data } = engine;
  const found: Series[] = [];
  const look = (events: Iterable<M.Tx>, keyOf: (event: M.Tx, expense: M.Expense | undefined) => string | null): M.Tx[] => {
    const groups = new Map<string, M.Tx[]>();
    for (const event of events) {
      const key = keyOf(event, data.expense.get(event.expense_id ?? ''));
      if (key === null) continue;
      const group = groups.get(key);
      if (group) group.push(event);
      else groups.set(key, [event]);
    }
    const left: M.Tx[] = [];
    for (const group of groups.values()) {
      const mine = seriesIn(engine, group);
      found.push(...mine.map(({ series }) => series));
      const used = new Set(mine.flatMap(({ of }) => of));
      if (used.size < group.length) for (const event of group) if (!used.has(event)) left.push(event);
    }
    return left;
  };
  const candidates = data.events
    .filter((event) => isLive(event) && (event.type === 'PURCHASE' || event.type === 'INVESTMENT'))
    .reverse(); // Oldest first.
  const left = look(
    candidates,
    (event, expense) => `${event.currency} ${expense?.platform_id ?? ''} ${titleKey(expense?.title ?? event.description ?? '')}`,
  );
  // Then bills whose title is another one every time.
  const at = (event: M.Tx): string => when(event);
  look(
    left.sort((a, b) => (at(a) < at(b) ? -1 : at(a) > at(b) ? 1 : 0)),
    (event, expense) => (expense?.platform_id && isBill(engine, [event]) ? `${event.currency} ${expense.platform_id}` : null),
  );
  return found;
}

/** The regular payments in a group, each with all the payments that it accounts for. */
function seriesIn(engine: Engine, group: readonly M.Tx[]): { readonly series: Series; readonly of: readonly M.Tx[] }[] {
  if (group.length < 2) return [];
  const whole = seriesOf(engine, group);
  if (whole) return [{ series: whole, of: group }];
  const found: { series: Series; of: readonly M.Tx[] }[] = [];
  const byAmount = [...group].sort((a, b) => a.amount_minor - b.amount_minor);
  let start = 0;
  for (let index = 1; index <= byAmount.length; index++) {
    const amount = byAmount[index]?.amount_minor;
    if (amount !== undefined && amount <= (byAmount[index - 1]?.amount_minor ?? 0) * 1.1) continue;
    const part = new Set(byAmount.slice(start, index));
    if (part.size > 1 && part.size < group.length) {
      const of = group.filter((event) => part.has(event));
      const series = seriesOf(engine, of);
      if (series) found.push({ series, of });
    }
    start = index;
  }
  return found;
}

// Schedules ----------------------------------------------------------------------------------------------------------------------

/** The payments that a schedule stands for. */
function paymentsOf(engine: Engine, schedule: M.RecurringRow, series: readonly Series[]): readonly M.Tx[] {
  const named = new Set(engine.paymentsFor(schedule));
  const away = (event: M.Tx): number => Math.abs(event.amount_minor - schedule.expected_amount_minor);
  const [closest] = series
    .filter((one) => one.events.some((event) => named.has(event)))
    .sort((a, b) => median(a.events.map(away)) - median(b.events.map(away)));
  return closest?.events ?? [...named].reverse().filter((event) => away(event) <= schedule.expected_amount_minor);
}

/**
 * The first day that no payment has met yet. A payment up to half a period early is for the coming day. A later one is for
 * the day that was missed, unless the next one is only days away.
 */
function openDue(engine: Engine, schedule: M.RecurringRow, payments: readonly M.Tx[]): LocalDate | null {
  const rhythm: Rhythm = { frequency: schedule.frequency, days: schedule.custom_interval_days };
  let due = schedule.next_due_date.slice(0, 10);
  const length = lengthOf(rhythm);
  for (const event of payments) {
    if (event.created_at <= schedule.updated_at) continue; // Whoever set the day knew of this one.
    const paid = day(engine, event);
    if (schedule.frequency === 'ONE_TIME') {
      if (paid >= schedule.start_date.slice(0, 10)) return null;
      continue;
    }
    while (paid >= addDays(step(due, rhythm), -slack(length))) due = step(due, rhythm);
    if (paid >= addDays(due, -Math.floor(length / 2))) due = step(due, rhythm);
  }
  return schedule.end_date !== null && due > schedule.end_date.slice(0, 10) ? null : due;
}

/** Schedules whose payment came in some other way than through Record payment, with how often to move each one on. */
export function paidSchedules(engine: Engine): { readonly id: string; readonly times: number }[] {
  const active = engine.data.recurring.filter((row) => row.status === 'ACTIVE' && row.frequency !== 'ONE_TIME');
  if (active.length === 0) return [];
  const series = regular(engine);
  return active.flatMap((row) => {
    const due = openDue(engine, { ...row, end_date: null }, paymentsOf(engine, row, series));
    let times = 0;
    for (let at = row.next_due_date.slice(0, 10); due !== null && at < due; times++)
      at = step(at, { frequency: row.frequency, days: row.custom_interval_days });
    return times > 0 ? [{ id: row.id, times }] : [];
  });
}

// Card bills ---------------------------------------------------------------------------------------------------------------------

const onDay = (month: LocalDate, dayOfMonth: number): LocalDate => {
  const first = `${month.slice(0, 7)}-01`;
  const last = addDays(addMonths(first, 1), -1);
  const wanted = addDays(first, dayOfMonth - 1);
  return wanted > last ? last : wanted;
};

function cardBill(engine: Engine, source: M.Source, today: LocalDate): CardBill | null {
  const { bill_date: closes, bill_payment_due_date: dueDay } = source;
  if (source.type !== 'CREDIT_CARD' || source.archived_at !== null || dueDay === null) return null;
  if (closes === null) {
    const due = onDay(today, dueDay);
    return source.balance > 0
      ? {
          source,
          due: due < today ? onDay(addMonths(`${today.slice(0, 7)}-01`, 1), dueDay) : due,
          left: source.balance,
          statement: null,
        }
      : null;
  }
  let statement = onDay(today, closes);
  if (statement >= today) statement = onDay(addMonths(`${today.slice(0, 7)}-01`, -1), closes);
  let due = onDay(statement, dueDay);
  if (due <= statement) due = onDay(addMonths(`${statement.slice(0, 7)}-01`, 1), dueDay);
  const end = new Date(Date.parse(bounds({ from: statement, to: statement }, engine.zone)[1]) - 1).toISOString();
  let left = engine.balanceAt(source, end);
  for (const event of engine.data.events) {
    if (when(event) <= end) break; // Newest first.
    if (event.status !== 'POSTED' || (event.type !== 'PAYMENT' && event.type !== 'TRANSFER')) continue;
    for (const entry of event.entries)
      if (entry.payment_source_id === source.id && entry.direction === 'CREDIT') left -= entry.amount_minor;
  }
  return left > 0 ? { source, due, left, statement } : null;
}

// Together -----------------------------------------------------------------------------------------------------------------------

export function upcoming(engine: Engine, today: LocalDate): Upcoming {
  const { data } = engine;
  const known = new Map<string, LocalDate>();
  for (const event of data.events) {
    if (known.size === data.sources.length) break;
    if (event.status !== 'POSTED') continue;
    for (const entry of event.entries)
      if (!known.has(entry.payment_source_id)) known.set(entry.payment_source_id, day(engine, event));
  }
  const stateOf = (due: LocalDate, sourceId: string | null): Pick<Due, 'state' | 'knownUntil'> => {
    const knownUntil = known.get(sourceId ?? '') ?? null;
    if (due >= today) return { state: 'upcoming', knownUntil };
    return { state: knownUntil !== null && knownUntil > due ? 'overdue' : 'unknown', knownUntil };
  };
  const amounts = (events: readonly M.Tx[]): Pick<Due, 'expected' | 'between'> => {
    const latest = events.slice(-6).map((event) => event.amount_minor);
    const [low, high] = [Math.min(...latest), Math.max(...latest)];
    const last = latest.at(-1) ?? 0;
    if (steady(events.slice(-6))) return { expected: last, between: null };
    return { expected: latest.length < 3 ? last : median(latest), between: [low, high] };
  };

  const series = regular(engine);
  const taken = new Set<M.Tx>();
  const dues: Due[] = [];
  const stopped: Due[] = [];
  for (const row of data.recurring) {
    const payments = paymentsOf(engine, row, series);
    for (const event of payments) taken.add(event); // Also of a paused schedule: the owner knows about it.
    if (row.status !== 'ACTIVE') continue;
    const due = openDue(engine, row, payments);
    if (due === null) continue;
    const expense = data.expense.get(row.expense_id);
    dues.push({
      scheduleId: row.id,
      title: expense?.title ?? 'Recurring expense',
      last: payments.at(-1) ?? null,
      payments: payments.length,
      rhythm: { frequency: row.frequency, days: row.custom_interval_days },
      due,
      expected: row.expected_amount_minor,
      between: null,
      currency: row.currency,
      sourceId: row.payment_source_id,
      ...stateOf(due, row.payment_source_id ?? payments.at(-1)?.entries[0]?.payment_source_id ?? null),
    });
  }
  for (const { events, rhythm } of series) {
    const last = events.at(-1);
    if (!last || events.some((event) => taken.has(event))) continue;
    const due = step(day(engine, last), rhythm);
    const sourceId = last.entries[0]?.payment_source_id ?? null;
    const length = lengthOf(rhythm);
    const row: Due = {
      scheduleId: null,
      title: engine.row(last).title,
      last,
      payments: events.length,
      rhythm,
      due,
      currency: last.currency,
      sourceId,
      ...amounts(events),
      ...stateOf(due, sourceId),
    };
    const late = daysBetween(due, today);
    const open = data.source.get(sourceId ?? '')?.archived_at === null;
    if (open && late <= (row.state === 'unknown' ? 120 : Math.max(20, Math.min(length, 60)))) dues.push(row);
    else if (late <= 400) stopped.push(row);
  }
  const byDue = (a: { due: string }, b: { due: string }): number => (a.due < b.due ? -1 : a.due > b.due ? 1 : 0);
  return {
    dues: dues.sort(byDue),
    stopped: stopped.sort((a, b) => byDue(b, a)),
    cards: data.sources.flatMap((source) => cardBill(engine, source, today) ?? []).sort(byDue),
  };
}
