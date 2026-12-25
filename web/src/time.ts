/** Instants are ISO strings in UTC with milliseconds, so they sort as text. Dates are YYYY-MM-DD. */

export type Instant = string;
export type LocalDate = string;

export interface DateRange {
  readonly from: LocalDate;
  readonly to: LocalDate;
}

export const now = (): Instant => new Date().toISOString();

const DAY = 86_400_000;
const formatters = new Map<string, Intl.DateTimeFormat>();

function formatter(zone: string): Intl.DateTimeFormat {
  let value = formatters.get(zone);
  if (!value) {
    value = new Intl.DateTimeFormat('en-GB', {
      timeZone: zone,
      hourCycle: 'h23',
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
    });
    formatters.set(zone, value);
  }
  return value;
}

function readClock(ms: number, zone: string): number {
  const parts: Record<string, number> = {};
  for (const part of formatter(zone).formatToParts(ms)) parts[part.type] = Number(part.value);
  return Date.UTC(
    parts['year'] ?? 0,
    (parts['month'] ?? 1) - 1,
    parts['day'] ?? 1,
    parts['hour'] ?? 0,
    parts['minute'] ?? 0,
    parts['second'] ?? 0,
  );
}

const MAX_DAYS = 20_000;
const offsets = new Map<string, Map<number, number | null>>();

/**
 * The wall-clock time in a zone, expressed as if it were UTC milliseconds. Asking for it is slow, so the difference with
 * UTC is kept for every day on which the clocks do not change.
 */
function wallClock(ms: number, zone: string): number {
  const days = offsets.get(zone) ?? new Map<number, number | null>();
  offsets.set(zone, days);
  const day = Math.floor(ms / DAY);
  let offset = days.get(day);
  if (offset === undefined) {
    const start = readClock(day * DAY, zone) - day * DAY;
    const end = readClock((day + 1) * DAY, zone) - (day + 1) * DAY;
    offset = start === end ? start : null;
    if (days.size >= MAX_DAYS) days.clear();
    days.set(day, offset);
  }
  return offset === null ? readClock(ms, zone) : Math.floor(ms / 1000) * 1000 + offset;
}

export function isZone(zone: string): boolean {
  try {
    formatter(zone);
    return true;
  } catch {
    return false;
  }
}

export const isDate = (text: string): boolean =>
  /^\d{4}-\d{2}-\d{2}$/.test(text) && !Number.isNaN(Date.parse(text)) && toDate(Date.parse(text)) === text;

const toDate = (ms: number): LocalDate => new Date(ms).toISOString().slice(0, 10);
const utc = (date: LocalDate): number => Date.parse(`${date}T00:00:00Z`);

export const localDate = (instant: Instant, zone: string): LocalDate => toDate(wallClock(Date.parse(instant), zone));

/** The instant at which the wall clock in a zone reads this date and time. */
function atWallClock(target: number, zone: string): number {
  let ms = target;
  for (let i = 0; i < 3; i++) ms += target - wallClock(ms, zone);
  return ms;
}

export function startOfDay(date: LocalDate, zone: string): Instant {
  let ms = atWallClock(utc(date), zone);
  // Where the clocks skip midnight, the day starts at the first moment that exists.
  while (toDate(wallClock(ms, zone)) < date) ms += 15 * 60_000;
  return new Date(ms).toISOString();
}

/** Both days count: from the start of From up to the start of the day after To. */
export const bounds = (range: DateRange, zone: string): readonly [Instant, Instant] => [
  startOfDay(range.from, zone),
  startOfDay(addDays(range.to, 1), zone),
];

/** Now for an event dated today, otherwise noon that day, which keeps it on the chosen day. */
export function instantFor(date: LocalDate, zone: string, at: Instant = now()): Instant {
  if (localDate(at, zone) === date) return at;
  return new Date(atWallClock(utc(date) + DAY / 2, zone)).toISOString();
}

/** A time of day on a date in a zone. */
export const instantAt = (date: LocalDate, minutes: number, zone: string): Instant =>
  new Date(atWallClock(utc(date) + minutes * 60_000, zone)).toISOString();

export const addDays = (date: LocalDate, days: number): LocalDate => toDate(utc(date) + days * DAY);
export const daysBetween = (from: LocalDate, to: LocalDate): number => Math.round((utc(to) - utc(from)) / DAY);

/** Adds months, keeping the day where it exists: 31 January plus one month is the last day of February. */
export function addMonths(date: LocalDate, months: number): LocalDate {
  const [year = 1970, month = 1, day = 1] = date.split('-').map(Number);
  const first = new Date(Date.UTC(year, month - 1 + months, 1));
  const last = new Date(Date.UTC(first.getUTCFullYear(), first.getUTCMonth() + 1, 0)).getUTCDate();
  return toDate(Date.UTC(first.getUTCFullYear(), first.getUTCMonth(), Math.min(day, last)));
}

export function monthOf(date: LocalDate): DateRange {
  const from = `${date.slice(0, 7)}-01`;
  return { from, to: addDays(addMonths(from, 1), -1) };
}

/** Monday-based weeks that overlap a range, each clipped to it. */
export function weeksIn(range: DateRange): DateRange[] {
  const weeks: DateRange[] = [];
  let from = range.from;
  while (from <= range.to) {
    const weekday = new Date(utc(from)).getUTCDay();
    const sunday = addDays(from, weekday === 0 ? 0 : 7 - weekday);
    const to = sunday > range.to ? range.to : sunday;
    weeks.push({ from, to });
    from = addDays(to, 1);
  }
  return weeks;
}

const MONTHS = [
  'January',
  'February',
  'March',
  'April',
  'May',
  'June',
  'July',
  'August',
  'September',
  'October',
  'November',
  'December',
];
const WEEKDAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
const monthName = (date: LocalDate): string => MONTHS[Number(date.slice(5, 7)) - 1] ?? '';

export const formatDay = (date: LocalDate): string => `${date.slice(8, 10)} ${monthName(date).slice(0, 3)} ${date.slice(0, 4)}`;
export const formatDayShort = (date: LocalDate): string => `${Number(date.slice(8, 10))} ${monthName(date).slice(0, 3)}`;
export const formatWeekday = (date: LocalDate): string =>
  `${WEEKDAYS[new Date(utc(date)).getUTCDay()]}, ${formatDayShort(date)} ${date.slice(0, 4)}`;
export const formatMonth = (date: LocalDate): string => `${monthName(date)} ${date.slice(0, 4)}`;

export function formatRange(range: DateRange): string {
  const month = monthOf(range.from);
  if (month.from === range.from && month.to === range.to) return formatMonth(range.from);
  return range.from === range.to ? formatDay(range.from) : `${formatDay(range.from)} – ${formatDay(range.to)}`;
}

export function formatDateTime(instant: Instant, zone: string): string {
  const clock = new Date(wallClock(Date.parse(instant), zone));
  const hours = clock.getUTCHours();
  return `${formatDay(toDate(clock.getTime()))}, ${hours % 12 || 12}:${String(clock.getUTCMinutes()).padStart(2, '0')} ${hours < 12 ? 'AM' : 'PM'}`;
}
