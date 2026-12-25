import { createHash } from 'node:crypto';
import { setImmediate as breathe } from 'node:timers/promises';
import { z } from 'zod';
import type { Context } from '../context.js';
import * as M from '../db/model.js';
import { type Classification, LedgerError, newId, type Posting } from '../ledger/core.js';
import type { PurchaseDraft, PurchaseLine } from '../ledger/writer.js';
import { allocate, formatMoney, lineTotal } from '../money.js';
import { balanceEffect } from '../reporting/engine.js';
import { paidSchedules } from '../reporting/upcoming.js';
import { addDays, bounds, daysBetween, instantAt, instantFor, type LocalDate, localDate, startOfDay } from '../time.js';
import {
  type EvidenceOfFile,
  type FileKind,
  type FileRow,
  type FileStatus,
  type ImportFiles,
  isStatement,
  type OpenRow,
} from './files.js';
import { alike, amountOf, isUpiReference, Names, normalReference, readable, referencesIn, words } from './names.js';
import { type ImportInput, type Item, type Row, type RowType, rowSchema } from './rows.js';
import { ImportWriter } from './writer.js';

/** An order says best what was bought, a statement least. The better source names a payment. */
const RANK: Readonly<Record<FileKind, number>> = {
  order: 5,
  email: 4,
  payment_app: 3,
  other: 2,
  card_statement: 1,
  bank_statement: 1,
};
/** Types that a line gets while nobody knows what it was. A document that knows more replaces them. */
const VAGUE: ReadonlySet<M.TxType> = new Set(['OTHER', 'WITHDRAWAL', 'DEPOSIT']);
const DAYS = { order: 12, transfer: 5, other: 4 } as const;
/** A list of hundreds of orders is not the document of each of them. */
const MOST_OWNERS = 20;
/** After this many lines, other visitors of the server get their turn. */
const TURN = 25;

export interface Candidate {
  readonly id: string;
  readonly type: M.TxType;
  readonly status: M.TxStatus;
  readonly date: LocalDate;
  readonly title: string;
  readonly merchant: string | null;
  readonly days_apart: number;
}
interface Found extends Candidate {
  readonly platformId: string | null;
  readonly expenseId: string | null;
  readonly sides: number;
  readonly evidence: readonly EvidenceOfFile[];
  readonly described: readonly string[];
  /** Lines that were put with this payment, although this one fits better. They look for another. */
  readonly evict: readonly EvidenceOfFile[];
}
export interface OpenLine {
  readonly key: string;
  readonly reason: string;
  readonly candidates?: readonly Candidate[];
}
export interface StatementCheck {
  readonly ok: boolean;
  readonly lines_add_up_to: string;
  readonly balance_changed_by: string;
  readonly difference: string;
}
export interface Report {
  readonly file_id: string;
  readonly status: FileStatus;
  readonly saved: number;
  readonly matched: number;
  readonly already: number;
  readonly open: readonly OpenLine[];
  readonly open_total: number;
  readonly notes: readonly string[];
  readonly statement_check?: StatementCheck;
}
type Outcome =
  | { readonly kind: 'saved' | 'matched' | 'already'; readonly eventId: string; readonly note?: string }
  | { readonly kind: 'open'; readonly reason: string; readonly candidates?: readonly Candidate[] };

/** A line with everything looked up that does not depend on the ledger's payments. */
interface Line {
  readonly row: Row;
  readonly file: FileRow;
  readonly kind: FileKind;
  readonly account: M.SourceRow | null;
  readonly direction: M.Direction | null;
  readonly amount: number;
  readonly currency: string;
  readonly at: string;
  readonly references: readonly string[];
  readonly platformId: string | null;
  readonly texts: readonly string[];
}

/** What the items of an order need. */
interface Ordered {
  readonly row: Pick<Row, 'items' | 'charges' | 'discount' | 'original' | 'necessity'>;
  readonly currency: string;
  readonly amount: number;
}

const DIRECTION: Partial<Record<RowType, M.Direction>> = {
  purchase: 'DEBIT',
  refund: 'CREDIT',
  cashback: 'CREDIT',
  income: 'CREDIT',
  withdrawal: 'DEBIT',
  fee: 'DEBIT',
  forex_fee: 'DEBIT',
  tax: 'DEBIT',
};
const TYPE: Partial<Record<RowType, M.TxType>> = {
  income: 'DEPOSIT',
  withdrawal: 'WITHDRAWAL',
  interest: 'INTEREST',
  fee: 'BANK_FEE',
  forex_fee: 'FOREX_FEE',
  tax: 'TAX',
  investment: 'INVESTMENT',
  adjustment: 'ADJUSTMENT',
  other: 'OTHER',
};
const referencesOf = (row: Row): string[] => [
  ...new Set([...(row.references ?? []).map(normalReference), ...referencesIn(row.text ?? '')]),
];
const groupOf = (kind: FileKind | null): string => (isStatement(kind) ? 'statement' : (kind ?? 'other'));
const other = (direction: M.Direction): M.Direction => (direction === 'DEBIT' ? 'CREDIT' : 'DEBIT');
const isTransfer = (type: string): boolean => type === 'transfer' || type === 'card_payment';

/** The same line of the same file always gets the same ID, so sending it again cannot enter it twice. */
function idFor(...parts: readonly (string | number)[]): string {
  const hex = createHash('sha256').update(parts.join('\u0000')).digest('hex');
  const variant = ((Number.parseInt(hex.charAt(16), 16) & 3) | 8).toString(16);
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-4${hex.slice(13, 16)}-${variant}${hex.slice(17, 20)}-${hex.slice(20, 32)}`;
}

/**
 * Turns the lines of statements, payment apps and orders into payments, each counted once. A line first looks for a
 * payment that is there already, from another file or entered by hand: by a reference number, or by account, amount,
 * date and payee. If it finds one, it adds what it knows. If it might be one, it waits for a decision.
 */
export class Importer {
  readonly writer: ImportWriter;
  private readonly files: ImportFiles;
  private names: Names | null = null;
  private seq = 0;
  private last: Promise<unknown> = Promise.resolve();

  constructor(private readonly context: Context) {
    this.writer = new ImportWriter(context.sql);
    this.files = context.imports;
  }

  /** One at a time: two files with the same payment must not both think that it is new. */
  private alone<T>(action: () => Promise<T> | T): Promise<T> {
    const result = this.last.then(action);
    this.last = result.catch(() => undefined);
    return result;
  }

  /** Names stay in memory between files, unless something else changed them meanwhile. */
  private known(): Names {
    const { sql } = this.context;
    if (this.names) {
      const changed = sql.one(
        "SELECT 1 FROM sync_change WHERE seq > ? AND kind IN ('platform', 'category', 'expense', 'payment_source') LIMIT 1",
        this.seq,
      );
      if (!changed) return this.names;
    }
    this.names = new Names(sql, this.files);
    return this.names;
  }
  private remembered(): void {
    this.seq = this.context.sql.one<{ seq: number }>("SELECT seq FROM sqlite_sequence WHERE name = 'sync_change'")?.seq ?? 0;
  }
  /** Finds records by name, for other tools. */
  lookup(): Names {
    return this.known();
  }
  forgetNames(): void {
    this.names = null;
  }

  /** The items of an order, for a purchase that is there already. */
  addItems(id: string, items: readonly Item[], charges: NonNullable<Row['charges']>, discount: Row['discount']): void {
    const event = this.context.sql.one<M.TxRow>('SELECT * FROM financial_transaction WHERE id = ?', id);
    if (!event) throw new LedgerError(`There is no transaction ${id}`);
    const row = { items: [...items], charges, ...(discount !== undefined && { discount }) };
    const lines = this.linesOf({ row, currency: event.currency, amount: event.amount_minor }, this.known());
    this.context.sql.write(() => {
      const chosen = this.categoryChosen(id);
      this.writer.addLines(id, lines);
      if (!chosen) this.splitByItems(id);
    });
  }

  private get zone(): string {
    return this.context.sql.one<{ value: string }>("SELECT value FROM app_setting WHERE key = 'reporting_zone'")?.value ?? 'UTC';
  }

  // Importing a file -------------------------------------------------------------------------------------------------------

  import(input: ImportInput, agent: string): Promise<Report> {
    return this.alone(async () => {
      const names = this.known();
      const { file: about } = input;
      const account = about.account === undefined ? null : names.account(about.account);
      if (isStatement(about.kind) && !account) throw new LedgerError('Say which account this statement is of');
      const keys = new Set(input.rows.map((row) => row.key));
      if (keys.size !== input.rows.length)
        throw new LedgerError('Two lines have the same key. Keys must be unique within a file.');
      const read = (value: string | number | undefined): number | null =>
        value === undefined || !account ? null : amountOf(value, account.currency, { allowZero: true, allowNegative: true });
      const sha256 = about.sha256 ?? createHash('sha256').update(about.name).digest('hex');
      const known = {
        name: about.name,
        kind: about.kind,
        agent,
        ...(about.size !== undefined && { size: about.size }),
        ...(account && { account_id: account.id }),
        ...(about.period && { period_from: about.period.from, period_to: about.period.to }),
        opening: read(about.opening_balance),
        closing: read(about.closing_balance),
      };
      if (about.period && about.period.from > about.period.to) throw new LedgerError('The period ends before it starts');

      if (input.dry_run)
        return this.preview(input.rows, this.files.bySha(sha256) ?? ({ id: '', sha256, ...known } as FileRow), names);

      const file = this.files.remember(sha256, known);
      const totals = { saved: 0, matched: 0, already: 0 };
      const open: OpenLine[] = [];
      const notes: string[] = [];
      try {
        for (const [index, row] of input.rows.entries()) {
          if (index % TURN === TURN - 1) await breathe();
          const outcome = this.take(row, file, names);
          if (outcome.kind === 'open')
            open.push({ key: row.key, reason: outcome.reason, ...(outcome.candidates && { candidates: outcome.candidates }) });
          else {
            totals[outcome.kind]++;
            if (outcome.note) notes.push(`${row.key}: ${outcome.note}`);
          }
        }
      } finally {
        this.remembered();
      }
      if (totals.saved + totals.matched > 0) this.settleSchedules(input.rows);
      return this.finish(file.id, input.more === true, totals, open, notes);
    });
  }

  /** A schedule whose payment arrives in a statement moves on, as it does when the owner records the payment. */
  private settleSchedules(rows: readonly Row[]): void {
    const first = this.context.sql.one<{ due: string | null }>(
      "SELECT min(next_due_date) AS due FROM recurring_expense WHERE status = 'ACTIVE' AND frequency <> 'ONE_TIME'",
    )?.due;
    if (!first || rows.every((row) => daysBetween(row.date, first.slice(0, 10)) > 185)) return; // Too old to pay for any of them.
    for (const { id, times } of paidSchedules(this.context.engine()))
      for (let time = 0; time < times; time++) this.writer.advanceRecurring(id);
  }

  private finish(
    fileId: string,
    more: boolean,
    totals: { readonly saved: number; readonly matched: number; readonly already: number },
    open: readonly OpenLine[],
    notes: string[],
  ): Report {
    const check = this.settle(fileId, more, notes);
    this.fileDocument(fileId);
    const file = this.files.file(fileId);
    return {
      file_id: fileId,
      status: file?.status ?? 'partial',
      ...totals,
      open: open.slice(0, 40),
      open_total: this.files.sums(fileId).open,
      notes: notes.slice(0, 40),
      ...(check && { statement_check: check }),
    };
  }

  /** Puts the file itself, once it was uploaded, with its account or with the payments that it is about. */
  fileDocument(fileId: string): void {
    const file = this.files.file(fileId);
    if (!file?.document_id) return;
    const document = file.document_id;
    if (file.account_id !== null) {
      this.writer.put({ kind: 'SOURCE', id: file.account_id }, document);
      return;
    }
    const events = [...new Set(this.files.evidenceIn(fileId).map((row) => row.event_id))];
    if (events.length > MOST_OWNERS) return;
    for (const id of events) {
      const event = this.context.sql.one<{ expense_id: string | null }>(
        'SELECT expense_id FROM financial_transaction WHERE id = ?',
        id,
      );
      if (event)
        this.writer.put(event.expense_id ? { kind: 'EXPENSE', id: event.expense_id } : { kind: 'TRANSACTION', id }, document);
    }
  }

  /** Decides whether a file is done, and moves the start of its account if this is the oldest statement of it. */
  private settle(fileId: string, more: boolean, notes: string[]): StatementCheck | null {
    const file = this.files.file(fileId);
    if (!file) return null;
    const { effect, lines, open } = this.files.sums(fileId);
    const account = file.account_id === null ? undefined : this.source(file.account_id);
    let check: StatementCheck | null = null;
    if (account && file.opening !== null && file.closing !== null) {
      const show = (minor: number): string => formatMoney(minor, account.currency);
      const changed = file.closing - file.opening;
      check = {
        ok: changed === effect,
        lines_add_up_to: show(effect),
        balance_changed_by: show(changed),
        difference: show(changed - effect),
      };
    }
    const problems = [
      more && 'More lines follow',
      open > 0 && `${open} of ${lines} lines wait for a decision`,
      check && !check.ok && `The lines differ from the balances by ${check.difference}`,
    ].filter((text) => typeof text === 'string');
    this.files.setStatus(fileId, problems.length === 0 ? 'done' : 'partial', problems.join('. ') || null);
    if (account && !more) this.anchor(account, notes);
    return check;
  }

  private source(id: string): M.SourceRow | undefined {
    return this.context.sql.one<M.SourceRow>('SELECT * FROM payment_source WHERE id = ?', id);
  }

  /**
   * The oldest statement says what an account held before everything that is known. When an older one arrives, that
   * moment moves back, whatever the order of the files.
   */
  private anchor(account: M.SourceRow, notes: string[]): void {
    const first = this.files.statements(account.id).find((row) => row.opening !== null);
    if (!first || first.opening === null || first.period_from === null) return;
    const { zone } = this;
    const start = first.period_from;
    // The other side of a transfer can have another date, so days near the start are decided by the account's own statement.
    const earlier = this.context.sql.all<{ id: string; at: string; direction: M.Direction; amount: number }>(
      `SELECT t.id, t.posted_date AS at, e.direction, e.amount_minor AS amount FROM financial_transaction t
       CROSS JOIN account_entry e ON e.transaction_id = t.id
       WHERE t.status = 'POSTED' AND t.posted_date < ? AND e.payment_source_id = ?`,
      startOfDay(addDays(start, DAYS.order), zone),
      account.id,
    );
    let before = 0;
    for (const row of earlier) {
      const day = localDate(row.at, zone);
      const close = Math.abs(daysBetween(day, start)) <= DAYS.order;
      if (((close && this.files.statementDate(row.id, account.id)) || day) < start)
        before += balanceEffect(account, row.direction, row.amount);
    }
    const opening = first.opening - before;
    const now = this.source(account.id)?.opening_balance_minor;
    if (now === undefined || now === opening) return;
    this.writer.setOpeningBalance(account.id, opening, `Opening balance taken from ${first.name}`);
    notes.push(
      `Opening balance of ${account.name} is now ${formatMoney(opening, account.currency)}, from its oldest statement (${first.period_from}). It was ${formatMoney(now, account.currency)}.`,
    );
  }

  private preview(rows: readonly Row[], file: FileRow, names: Names): Report {
    const totals = { saved: 0, matched: 0, already: 0 };
    const open: OpenLine[] = [];
    let effect = 0;
    for (const row of rows) {
      try {
        if (file.id !== '' && this.files.evidenceFor(file.id, row.key)) totals.already++;
        else {
          const line = this.read(row, file, names, false);
          if (line.account && line.direction) effect += balanceEffect(line.account, line.direction, line.amount);
          const search = this.search(line, names);
          if (search.match) totals.matched++;
          else if (search.unsure.length > 0) open.push({ key: row.key, reason: MAYBE, candidates: search.unsure.map(brief) });
          else totals.saved++;
        }
      } catch (error) {
        if (!(error instanceof LedgerError)) throw error;
        open.push({ key: row.key, reason: error.message });
      }
    }
    const account = file.account_id ? this.source(file.account_id) : undefined;
    const show = (minor: number): string => formatMoney(minor, account?.currency ?? 'INR');
    const changed = file.opening !== null && file.closing !== null ? file.closing - file.opening : null;
    return {
      file_id: file.id,
      status: file.status ?? 'new',
      ...totals,
      open: open.slice(0, 40),
      open_total: open.length,
      notes: ['Nothing was saved'],
      ...(account &&
        changed !== null && {
          statement_check: {
            ok: changed === effect,
            lines_add_up_to: show(effect),
            balance_changed_by: show(changed),
            difference: show(changed - effect),
          },
        }),
    };
  }

  // One line ----------------------------------------------------------------------------------------------------------------

  /** Enters a line, or keeps it as open with the reason. Every line is saved on its own, so one mistake stops only itself. */
  private take(row: Row, file: FileRow, names: Names, again = false): Outcome {
    const done = this.files.evidenceFor(file.id, row.key);
    if (done) return { kind: 'already', eventId: done.event_id };
    let line: Line | null = null;
    let outcome: Outcome;
    try {
      line = this.read(row, file, names, true);
      outcome = this.enter(line, names, again);
    } catch (error) {
      if (!(error instanceof LedgerError)) throw error;
      outcome = { kind: 'open', reason: error.message };
    }
    if (outcome.kind === 'open') {
      const effect = line?.account && line.direction ? balanceEffect(line.account, line.direction, line.amount) : 0;
      this.files.keepOpen({
        file_id: file.id,
        row_key: row.key,
        account_id: line?.account?.id ?? null,
        direction: line?.direction ?? null,
        amount: line?.amount ?? null,
        date: row.date,
        effect,
        type: row.type,
        reason: outcome.reason,
        row: JSON.stringify(row),
      });
    }
    return outcome;
  }

  private read(row: Row, file: FileRow, names: Names, create: boolean): Line {
    const kind = file.kind ?? 'other';
    const account =
      row.account !== undefined ? names.account(row.account) : file.account_id ? (this.source(file.account_id) ?? null) : null;
    const currency = account?.currency ?? row.original?.currency ?? this.currency();
    const amount = amountOf(row.amount, currency);
    const asked = row.direction === undefined ? undefined : row.direction === 'in' ? 'CREDIT' : 'DEBIT';
    const owed = account?.balance_kind === 'LIABILITY';
    const direction =
      DIRECTION[row.type] ??
      asked ??
      (row.type === 'card_payment'
        ? owed
          ? 'CREDIT'
          : 'DEBIT'
        : row.type === 'interest'
          ? owed
            ? 'DEBIT'
            : 'CREDIT'
          : row.type === 'investment'
            ? 'DEBIT'
            : null);
    if (direction === null) throw new LedgerError(`Say the direction of this ${row.type}: in or out`);
    const { zone } = this;
    const minutes = row.time === undefined ? null : Number(row.time.slice(0, 2)) * 60 + Number(row.time.slice(3));
    const at = minutes === null ? instantFor(row.date, zone) : instantAt(row.date, minutes, zone);
    const text = row.text ?? '';
    const references = referencesOf(row);
    let platformId: string | null = null;
    if (row.merchant !== undefined) {
      const known = names.platformByName(row.merchant);
      if (known) platformId = known.id;
      else if (create && row.type === 'purchase') {
        platformId = this.writer.savePlatform({ id: newId(), name: row.merchant, website: null, description: null });
        names.created({ id: platformId, name: row.merchant });
      }
    } else if (row.type === 'purchase' || row.type === 'refund') platformId = names.platformIn(`${row.title ?? ''} ${text}`);
    const merchant = row.merchant ?? this.platformName(platformId);
    const texts = [merchant, row.title, row.text].filter((part) => part !== undefined && part !== null);
    return { row, file, kind, account, direction, amount, currency, at, references, platformId, texts };
  }

  private currency(): string {
    return (
      this.context.sql.one<{ value: string }>("SELECT value FROM app_setting WHERE key = 'reporting_currency'")?.value ?? 'INR'
    );
  }
  private platformName(id: string | null): string | undefined {
    return id === null ? undefined : this.context.sql.one<{ name: string }>('SELECT name FROM platform WHERE id = ?', id)?.name;
  }

  private enter(line: Line, names: Names, again: boolean): Outcome {
    const { row, file } = line;
    const { decision } = row;
    if (typeof decision === 'object') {
      const target = this.found(decision.same_as, line);
      if (!target) throw new LedgerError('That transaction does not exist, or was cancelled');
      this.learnAlias(line, target, names);
      return this.merge(line, target, names);
    }
    const { id, exists } = this.freeId(file, row, again);
    if (exists) {
      this.witness(line, id, true); // The answer to an earlier call was lost, or the register of files was.
      return { kind: 'already', eventId: id };
    }
    if (decision !== 'new') {
      const { match, unsure } = this.search(line, names);
      if (match) return this.merge(line, match, names);
      if (unsure.length > 0) return { kind: 'open', reason: MAYBE, candidates: unsure.map(brief) };
    }
    if (!line.account)
      return {
        kind: 'open',
        reason:
          'No payment found for this, and no account given. Import the statement of the account that paid, then retry, or give the account.',
      };
    if (isTransfer(row.type)) return this.transfer(line, line.account, id, names);
    return { kind: 'saved', eventId: this.post(line, line.account, id, names) };
  }

  /** The ID for a line. Payments that were undone, or that belong to another line now, keep theirs, so a new attempt gets the next one. */
  private freeId(file: FileRow, row: Row, again = false): { readonly id: string; readonly exists: boolean } {
    for (let attempt = 1; ; attempt++) {
      const id = idFor(file.sha256, row.key, attempt);
      const event = this.context.sql.one<{ status: M.TxStatus }>('SELECT status FROM financial_transaction WHERE id = ?', id);
      if (!event) return { id, exists: false };
      if (event.status !== 'CANCELLED' && !again) return { id, exists: true };
    }
  }

  // Finding what is there already --------------------------------------------------------------------------------------------

  private search(line: Line, names: Names): { readonly match: Found | null; readonly unsure: readonly Found[] } {
    const { row, kind, references } = line;
    for (const reference of references) {
      for (const id of this.files.withReference(reference)) {
        const found = this.found(id, line);
        // An order number also stands on its refund, and on each part of it that was charged. The number of a standing
        // instruction or a customer comes back every month.
        if (!found || found.days_apart > DAYS.order) continue;
        // Another line of this file may have taken it only because it looked the same. The number decides.
        const taken = found.evidence.filter((e) => e.file_id === line.file.id && this.sameSide(e, line));
        if (taken.every((e) => !referencesOf(JSON.parse(e.row) as Row).includes(reference) && !e.row.includes('"decision"')))
          return { match: { ...found, evict: taken }, unsure: [] };
      }
    }
    const order = kind === 'order' || kind === 'email';
    const reach = isTransfer(row.type) ? DAYS.transfer : DAYS.order;
    const sure: Found[] = [];
    const likely: Found[] = [];
    const unsure: Found[] = [];
    for (const near of this.nearby(line, reach)) {
      if (this.contradicts(near.id, references)) continue;
      const mine = near.evidence.filter((e) => this.sameSide(e, line));
      const taken = mine.filter((e) => e.file_id === line.file.id || (groupOf(e.kind) === groupOf(kind) && e.date !== row.date));
      const closer = taken.length === 0 ? near.days_apart : this.closer(line, mine, taken);
      if (closer === null) continue;
      const found = { ...near, days_apart: closer, evict: taken };
      const fromStatement = mine.some((e) => isStatement(e.kind));
      if (fromStatement && isStatement(kind)) {
        // Two statements over the same days, such as a monthly and a yearly one, show a payment on the same date.
        if (found.days_apart === 0) (this.samePayee(line, found, names) ? sure : likely).push(found);
        continue;
      }
      const fromOrder = mine.some((e) => e.kind === 'order' || e.kind === 'email');
      const loose = found.sides > 1 || isTransfer(row.type);
      const limit = order || fromOrder ? DAYS.order : loose ? DAYS.transfer : DAYS.other;
      if (found.days_apart > limit) continue;
      if (found.sides > 1) {
        if (row.type !== 'purchase' && row.type !== 'refund') sure.push(found);
        else unsure.push(found);
        continue;
      }
      if (isTransfer(row.type) && !VAGUE.has(found.type)) continue;
      const same = this.samePayee(line, found, names);
      if (same === true) sure.push(found);
      else if (found.days_apart <= (order || fromOrder ? 3 : 1)) unsure.push(found);
    }
    const nearest = (a: Found, b: Found): number => a.days_apart - b.days_apart || (a.id < b.id ? -1 : 1);
    return { match: sure.sort(nearest)[0] ?? likely.sort(nearest)[0] ?? null, unsure: unsure.sort(nearest).slice(0, 4) };
  }

  /**
   * A payment stands for one line of each kind of document. Files come in any order, so a line can end up with the
   * neighbour of the payment that it belongs to, because its own was not there yet. Whoever is closer in time keeps it.
   */
  private closer(line: Line, mine: readonly EvidenceOfFile[], taken: readonly EvidenceOfFile[]): number | null {
    if (isStatement(line.kind) || taken.some((e) => e.row.includes('"decision"'))) return null;
    const others = mine.filter((e) => groupOf(e.kind) !== groupOf(line.kind));
    const day = (others.find((e) => isStatement(e.kind)) ?? others[0])?.date;
    if (day === undefined) return null;
    const apart = Math.abs(daysBetween(day, line.row.date));
    return taken.every((e) => Math.abs(daysBetween(day, e.date)) > apart) ? apart : null;
  }

  private samePayee(line: Line, found: Found, names: Names): boolean | null {
    if (line.platformId !== null) {
      if (found.platformId === line.platformId) return true;
      if (found.platformId === null && names.platformIn(found.described.join(' ')) === line.platformId) return true;
    }
    return alike(line.texts, found.described);
  }

  private sameSide(evidence: EvidenceOfFile, line: Line): boolean {
    return (
      evidence.direction === line.direction &&
      (evidence.account_id === null || line.account === null || evidence.account_id === line.account.id)
    );
  }

  /** Two payments with a UPI reference each, and not the same one. */
  private contradicts(eventId: string, references: readonly string[]): boolean {
    const mine = references.filter(isUpiReference);
    if (mine.length === 0) return false;
    const theirs = this.files.references(eventId).filter(isUpiReference);
    return theirs.length > 0 && !theirs.some((value) => mine.includes(value));
  }

  private static readonly COLUMNS =
    `t.id, t.type, t.status, coalesce(t.posted_date, t.transaction_date) AS at, t.description, t.notes,
    t.expense_id AS expenseId, x.title, x.platform_id AS platformId, p.name AS merchant,
    (SELECT count(*) FROM account_entry s WHERE s.transaction_id = t.id) AS sides`;
  private static readonly JOINS = `JOIN financial_transaction t ON t.id = e.transaction_id
    LEFT JOIN expense x ON x.id = t.expense_id LEFT JOIN platform p ON p.id = x.platform_id`;

  /** Payments of the same amount in the same direction, some days before or after. */
  private nearby(line: Line, days: number): Found[] {
    const { row, account, direction, amount } = line;
    const [from, to] = bounds({ from: addDays(row.date, -days), to: addDays(row.date, days) }, this.zone);
    const rows = account
      ? this.context.sql.all<Raw>(
          `SELECT ${Importer.COLUMNS} FROM account_entry e ${Importer.JOINS}
           WHERE e.payment_source_id = ? AND e.amount_minor = ? AND e.direction = ? AND t.status IN ('POSTED', 'PENDING')
             AND coalesce(t.posted_date, t.transaction_date) >= ? AND coalesce(t.posted_date, t.transaction_date) < ? LIMIT 200`,
          account.id,
          amount,
          direction,
          from,
          to,
        )
      : this.context.sql.all<Raw>(
          `SELECT ${Importer.COLUMNS} FROM financial_transaction t CROSS JOIN account_entry e ON e.transaction_id = t.id
             LEFT JOIN expense x ON x.id = t.expense_id LEFT JOIN platform p ON p.id = x.platform_id
           WHERE t.status = 'POSTED' AND t.posted_date >= ? AND t.posted_date < ? AND e.amount_minor = ? AND e.direction = ? LIMIT 200`,
          from,
          to,
          amount,
          direction,
        );
    return rows.map((raw) => this.describe(raw, line));
  }

  private found(id: string, line: Line): Found | undefined {
    const raw = this.context.sql.one<Raw>(
      `SELECT ${Importer.COLUMNS} FROM account_entry e ${Importer.JOINS}
       WHERE t.id = ? AND e.direction = ? AND (? IS NULL OR e.payment_source_id = ?) AND e.amount_minor = ? AND t.status IN ('POSTED', 'PENDING')`,
      id,
      line.direction,
      line.account?.id ?? null,
      line.account?.id ?? null,
      line.amount,
    );
    return raw && this.describe(raw, line);
  }

  private describe(raw: Raw, line: Line): Found {
    const evidence = this.files.evidenceOf(raw.id);
    const dates = evidence.filter((e) => this.sameSide(e, line)).map((e) => e.date);
    const date = localDate(raw.at, this.zone);
    const apart = Math.min(...(dates.length > 0 ? dates : [date]).map((d) => Math.abs(daysBetween(d, line.row.date))));
    return {
      id: raw.id,
      type: raw.type,
      status: raw.status,
      date,
      title: raw.title ?? raw.description ?? M.TX_TYPE[raw.type],
      merchant: raw.merchant,
      days_apart: apart,
      platformId: raw.platformId,
      expenseId: raw.expenseId,
      sides: raw.sides,
      evidence,
      described: [raw.merchant, raw.title, raw.description, raw.notes].filter((part) => part !== null),
      evict: [],
    };
  }

  // Adding to what is there --------------------------------------------------------------------------------------------------

  private merge(line: Line, found: Found, names: Names): Outcome {
    if (found.evict.length === 0) return this.mergeInto(line, found, names);
    for (const old of found.evict) {
      const given = JSON.parse(old.row) as Row;
      this.files.release(
        old,
        referencesOf(given).filter((value) => !line.references.includes(value)),
      );
      if (given.items?.length) this.writer.removeLines(found.id);
    }
    const created = found.evict.some((old) => old.created === 1);
    const outcome = this.mergeInto(line, found, names, created);
    for (const old of found.evict) {
      const file = this.files.file(old.file_id);
      if (!file) continue;
      this.take(rowSchema.parse(JSON.parse(old.row)), file, names, true);
      if (file.id !== line.file.id) this.settle(file.id, false, []);
    }
    return outcome;
  }

  private mergeInto(line: Line, found: Found, names: Names, created = false): Outcome {
    const { row, kind } = line;
    // Another document knows what this was: replace the vague entry by the real one.
    const better =
      VAGUE.has(found.type) &&
      found.sides === 1 &&
      found.evidence.length > 0 &&
      !['other', 'income', 'withdrawal'].includes(row.type);
    if (better && line.account && !isTransfer(row.type)) {
      const statement = found.evidence.some((e) => isStatement(e.kind));
      const at = statement
        ? (this.context.sql.one<{ at: string }>(
            'SELECT coalesce(posted_date, transaction_date) AS at FROM financial_transaction WHERE id = ?',
            found.id,
          )?.at ?? line.at)
        : line.at;
      const { id } = this.freeId(line.file, row);
      const eventId = this.context.sql.write(() => {
        this.writer.cancel(found.id, 'Replaced by what another document says');
        return this.post({ ...line, at }, line.account as M.SourceRow, id, names, statement);
      });
      this.files.move(found.id, eventId);
      return { kind: 'matched', eventId };
    }
    let note: string | undefined;
    this.context.sql.write(() => {
      if (isStatement(kind) && !found.evidence.some((e) => isStatement(e.kind))) this.writer.confirm(found.id, line.at);
      note = this.enrich(line, found, names);
    });
    this.witness(line, found.id, created);
    return { kind: 'matched', eventId: found.id, ...(note && { note }) };
  }

  /** Fills in what is missing. What the owner wrote stays; what an import wrote gives way to a better source. */
  private enrich(line: Line, found: Found, names: Names): string | undefined {
    const { row, kind, platformId } = line;
    const named = this.files.named(found.id);
    const untouched = named !== undefined && named.title === found.title;
    const wins = untouched && RANK[kind] > named.rank;
    const title = wins && (row.title || row.merchant) ? this.titleOf(line) : null;
    const isPurchase = found.type === 'PURCHASE';
    const chosen = this.categoryChosen(found.id);
    const category = isPurchase || found.sides === 1 ? this.categoryOf(line, names) : null;
    const has =
      this.context.sql.one('SELECT 1 FROM category_allocation WHERE transaction_id = ? LIMIT 1', found.id) !== undefined;
    this.writer.describe(found.id, {
      title,
      platformId:
        isPurchase && platformId !== null && (found.platformId === null || (wins && row.merchant !== undefined))
          ? platformId
          : null,
      description: null,
      notes: row.notes ?? null,
      categoryId: category !== null && (!has || (wins && row.category !== undefined)) ? category : null,
    });
    if (title !== null) this.files.setNamed(found.id, { title, rank: RANK[kind] });
    if (isPurchase && (row.items?.length ?? 0) > 0) {
      try {
        this.context.sql.db.transaction(() => {
          this.writer.addLines(found.id, this.linesOf(line, names));
          if (!chosen) this.splitByItems(found.id);
        })();
      } catch (error) {
        if (!(error instanceof LedgerError)) throw error;
        return `matched, but its items were not added: ${error.message}`;
      }
    }
    return undefined;
  }

  /** Whether someone set the category after the payment was entered. */
  private categoryChosen(id: string): boolean {
    const { sql } = this.context;
    return sql.one("SELECT 1 FROM audit_log WHERE entity_id = ? AND description = 'Categories split' LIMIT 1", id) !== undefined;
  }

  /**
   * An order of a face wash and a mouse belongs to two categories, and the items say which. Items without a category go to
   * that of the purchase. Delivery and the like are shared among them all.
   */
  private splitByItems(id: string): void {
    const { sql } = this.context;
    const event = sql.one<{ amount: number; expense: string | null }>(
      'SELECT amount_minor AS amount, expense_id AS expense FROM financial_transaction WHERE id = ?',
      id,
    );
    const before = sql.all<{ id: string }>(
      'SELECT DISTINCT category_id AS id FROM category_allocation WHERE transaction_id = ?',
      id,
    );
    if (!event?.expense || before.length > 1) return;
    const current = before[0]?.id ?? null;
    type Line = { quantity: number; price: number | null; discount: number | null; service: number; category: string | null };
    const lines = sql.all<Line>(
      `SELECT l.quantity, l.unit_price_minor AS price, l.discount_minor AS discount, i.category = 'SERVICE' AS service,
              (SELECT c.category_id FROM item_category c JOIN category k ON k.id = c.category_id
               WHERE c.item_id = i.id AND k.archived_at IS NULL ORDER BY c.rowid LIMIT 1) AS category
       FROM expense_item l JOIN item i ON i.id = l.item_id WHERE l.expense_id = ?`,
      event.expense,
    );
    if (lines.every((line) => line.category === null)) return;
    const worth = new Map<string, number>();
    for (const line of lines) {
      const category = line.category ?? (line.service ? null : current);
      if (category === null && !line.service) return; // Nobody said what part of it is for, so the whole stays open.
      if (category !== null)
        worth.set(category, (worth.get(category) ?? 0) + (lineTotal(line.quantity, line.price, line.discount) ?? 0));
    }
    const shares = allocate(event.amount, [...worth]).filter(([, share]) => share > 0);
    if (shares.length > 1 || (shares[0] && shares[0][0] !== current)) this.writer.splitCategories(id, shares);
  }

  /** Notes which line of which file a payment stands for, and the numbers that identify it. */
  private witness(line: Line, eventId: string, created: boolean): void {
    const { file, row, account, direction, amount, references } = line;
    this.files.sql.write(() => {
      this.files.addEvidence({
        file_id: file.id,
        row_key: row.key,
        event_id: eventId,
        account_id: account?.id ?? null,
        direction: direction ?? 'DEBIT',
        amount,
        date: row.date,
        effect: account && direction ? balanceEffect(account, direction, amount) : 0,
        created: created ? 1 : 0,
        row: JSON.stringify(row),
      });
      this.files.addReferences(eventId, references);
    });
    const all = this.files.references(eventId);
    if (all.length > 0) this.writer.setReference(eventId, all.slice(0, 5).join(', '));
    if (row.type === 'purchase') this.adopt(eventId, references);
  }

  /** Refunds and rewards with the number of this order that came first, because their file did. */
  private adopt(purchaseId: string, references: readonly string[]): void {
    for (const reference of references.filter((value) => !isUpiReference(value))) {
      for (const id of this.files.withReference(reference)) {
        const waits = this.context.sql.one(
          `SELECT 1 FROM financial_transaction t WHERE t.id = ? AND t.type IN ('REFUND', 'CASHBACK') AND t.status IN ('POSTED', 'PENDING')
             AND NOT EXISTS (SELECT 1 FROM transaction_relationship r WHERE r.source_transaction_id = t.id AND r.type IN ('REFUND_OF', 'CASHBACK_FOR'))`,
          id,
        );
        if (!waits) continue;
        try {
          this.writer.assign(id, purchaseId);
        } catch (error) {
          if (!(error instanceof LedgerError)) throw error; // Such as one that is larger than what was paid.
        }
      }
    }
  }

  /** "Grofers" on a statement was Blinkit once, so it is from now on. */
  private learnAlias(line: Line, found: Found, names: Names): void {
    const statement = isStatement(line.kind) || line.kind === 'payment_app';
    const platformId = statement ? found.platformId : line.platformId;
    const text = statement ? line.row.text : found.described.at(-1);
    if (platformId === null || !text || alike([this.platformName(platformId) ?? ''], [text]) === true) return;
    const [word] = words(text).filter((candidate) => candidate.length >= 5);
    if (word === undefined) return;
    this.files.addAlias(word, platformId);
    names.learnAlias(word, platformId);
  }

  // Entering something new ---------------------------------------------------------------------------------------------------

  private titleOf(line: Line): string {
    const { row, platformId } = line;
    return (row.title ?? row.merchant ?? this.platformName(platformId) ?? readable(row.text ?? '')).slice(0, 200);
  }

  private categoryOf(line: Line, names: Names): string | null {
    if (line.row.category !== undefined) return names.category(line.row.category);
    return line.platformId !== null && line.row.type === 'purchase' ? names.usualCategory(line.platformId) : null;
  }

  private postingOf(line: Line, confirmed = false): Posting {
    // An order alone does not prove that money moved. For cash there is nothing else to wait for.
    const waits =
      line.row.expected ?? (line.kind === 'order' && ['BANK_ACCOUNT', 'CREDIT_CARD'].includes(line.account?.type ?? ''));
    return { at: line.at, posted: confirmed || !waits };
  }

  private post(line: Line, account: M.SourceRow, id: string, names: Names, confirmed = false): string {
    const { row, amount, direction } = line;
    const posting = this.postingOf(line, confirmed);
    const title = this.titleOf(line);
    const categoryId = this.categoryOf(line, names);
    const methodId = row.payment_method === undefined ? null : names.method(row.payment_method).id;
    const common = { id, amount, posting, sourceId: account.id, description: title };
    switch (row.type) {
      case 'purchase':
        this.purchase(line, account, { id, title, categoryId, methodId, posting }, names);
        break;
      case 'refund':
        this.writer.recordRefund({ ...common, purchaseId: this.purchaseFor(line), categoryId });
        break;
      case 'cashback':
        this.writer.recordCashback({ ...common, purchaseId: this.purchaseFor(line) });
        break;
      default:
        this.writer.recordStandalone({
          ...common,
          type: TYPE[row.type] ?? 'OTHER',
          direction: direction ?? 'DEBIT',
          methodId,
          categoryId,
          notes: row.notes ?? (row.text !== title ? (row.text ?? null) : null),
        });
    }
    if (row.type === 'purchase' && row.text && row.text !== title)
      this.writer.describe(id, { ...NOTHING, notes: row.notes ?? row.text });
    this.files.setNamed(id, { title, rank: RANK[line.kind] });
    this.witness(line, id, true);
    return id;
  }

  /** Which purchase money came back for: as given, by an order number, or the only one that fits. */
  private purchaseFor(line: Line): string | null {
    const { row, references, account, amount, platformId } = line;
    if (row.purchase !== undefined) return row.purchase;
    const { sql } = this.context;
    const wanted = references.filter((value) => !isUpiReference(value)).flatMap((value) => this.files.withReference(value));
    for (const id of wanted) {
      const event = sql.one<{ type: M.TxType; amount: number; currency: string }>(
        "SELECT type, amount_minor AS amount, currency FROM financial_transaction WHERE id = ? AND status = 'POSTED'",
        id,
      );
      if (event?.type === 'PURCHASE' && event.amount >= amount && event.currency === account?.currency) return id;
    }
    if (platformId === null || !account || row.type !== 'refund') return null;
    const [from] = bounds({ from: addDays(row.date, -90), to: row.date }, this.zone);
    const same = sql.all<{ id: string }>(
      `SELECT t.id FROM account_entry e JOIN financial_transaction t ON t.id = e.transaction_id JOIN expense x ON x.id = t.expense_id
       WHERE e.payment_source_id = ? AND e.amount_minor = ? AND t.type = 'PURCHASE' AND t.status = 'POSTED' AND x.platform_id = ?
         AND t.posted_date >= ? AND t.posted_date <= ? AND t.id NOT IN (
           SELECT target_transaction_id FROM transaction_relationship WHERE type = 'REFUND_OF')`,
      account.id,
      amount,
      platformId,
      from,
      line.at,
    );
    return same.length === 1 ? (same[0]?.id ?? null) : null;
  }

  private purchase(
    line: Line,
    account: M.SourceRow,
    about: {
      readonly id: string;
      readonly title: string;
      readonly categoryId: string | null;
      readonly methodId: string | null;
      readonly posting: Posting;
    },
    names: Names,
  ): void {
    const { row, amount, platformId } = line;
    const foreign = row.original && row.original.currency !== account.currency ? row.original : null;
    const classification: Classification | null = row.necessity
      ? { necessity: row.necessity, predictability: 'PLANNED', frequency: row.subscription ? 'MONTHLY' : 'ONE_TIME' }
      : null;
    const draft: PurchaseDraft = {
      expenseId: idFor(about.id, 'expense'),
      transactionId: about.id,
      title: about.title,
      date: row.date,
      amount: foreign ? amountOf(foreign.amount, foreign.currency) : amount,
      currency: foreign ? foreign.currency : account.currency,
      posting: about.posting,
      sourceId: account.id,
      methodId: about.methodId,
      billed: foreign ? amount : null,
      platformId,
      newPlatform: null,
      description: null,
      categoryIds: about.categoryId === null ? [] : [about.categoryId],
      split: null,
      classification,
      isSubscription: row.subscription ?? null,
      lines: [],
      attachments: [],
    };
    this.writer.postPurchase({ ...draft, lines: row.items?.length ? this.linesOf(line, names) : [] });
    if (row.items?.length) this.splitByItems(about.id);
    if (platformId !== null && row.category !== undefined && about.categoryId !== null) names.learn(platformId, about.categoryId);
  }

  /** The items with delivery and the like, so that they add up to what was paid. */
  private linesOf(line: Ordered, names: Names): PurchaseLine[] {
    const { row } = line;
    const currency = row.original?.currency ?? line.currency;
    const total = row.original ? amountOf(row.original.amount, currency) : line.amount;
    const classification: Classification = {
      necessity: row.necessity ?? 'IMPORTANT',
      predictability: 'PLANNED',
      frequency: 'ONE_TIME',
    };
    const lines = new Map<
      string,
      { quantity: number; price: number; discount: number; new: { name: string; draft: PurchaseLine['newItem'] } | null }
    >();
    const add = (
      name: string,
      quantity: number,
      price: number,
      discount: number,
      draft: Omit<NonNullable<PurchaseLine['newItem']>, 'id'>,
    ): void => {
      const known = this.context.sql.one<{ id: string }>(
        'SELECT id FROM item WHERE name = ? COLLATE NOCASE AND archived_at IS NULL ORDER BY created_at LIMIT 1',
        name,
      );
      const same = [...lines].find(([id, other]) => id === known?.id || other.new?.name.toLowerCase() === name.toLowerCase());
      if (same) {
        // The ledger lists an item once per purchase.
        const [, before] = same;
        if (before.price !== price)
          throw new LedgerError(`"${name}" is listed twice at different prices. Tell the two apart by name.`);
        before.quantity += quantity;
        before.discount += discount;
        return;
      }
      const id = known?.id ?? newId();
      lines.set(id, { quantity, price, discount, new: known ? null : { name, draft: { ...draft, id } } });
    };
    const base = {
      company: null,
      weight: null,
      weightUnit: null,
      size: null,
      sizeUnit: null,
      description: null,
      validUntil: null,
      attachments: [],
    };
    for (const item of row.items ?? []) {
      const categoryId = item.category === undefined ? null : names.category(item.category);
      add(
        item.name,
        item.quantity,
        amountOf(item.unit_price, currency, { allowZero: true }),
        item.discount === undefined ? 0 : amountOf(item.discount, currency, { allowZero: true }),
        {
          ...base,
          name: item.name,
          company: item.brand ?? null,
          category: item.type,
          catalogCategoryIds: categoryId === null ? [] : [categoryId],
          classification,
        },
      );
    }
    if (row.discount !== undefined) {
      const discount = amountOf(row.discount, currency, { allowZero: true });
      const worth = [...lines].map(([id, one]) => [id, lineTotal(one.quantity, one.price, one.discount) ?? 0] as const);
      for (const [id, share] of allocate(discount, worth)) {
        const one = lines.get(id);
        if (one) one.discount += share;
      }
    }
    for (const charge of row.charges ?? []) {
      const amount = amountOf(charge.amount, currency, { allowZero: true });
      if (amount > 0)
        add(charge.name, 1, amount, 0, {
          ...base,
          name: charge.name,
          category: 'SERVICE',
          catalogCategoryIds: [],
          classification,
        });
    }
    const sum = [...lines.values()].reduce((all, one) => all + (lineTotal(one.quantity, one.price, one.discount) ?? 0), 0);
    if (sum !== total)
      throw new LedgerError(
        `Items, charges and discount come to ${formatMoney(sum, currency)}, but ${formatMoney(total, currency)} was paid. Add the missing charge or discount.`,
      );
    return [...lines].map(([itemId, one]) => ({
      itemId,
      newItem: one.new?.draft ?? null,
      quantity: one.quantity,
      unitPrice: one.price,
      discount: one.discount,
      notes: null,
    }));
  }

  // Transfers -----------------------------------------------------------------------------------------------------------------

  /** Money between own accounts has two sides, often on two statements. It is entered once both sides are known. */
  private transfer(line: Line, account: M.SourceRow, id: string, names: Names): Outcome {
    const { row, amount } = line;
    const direction = line.direction ?? 'DEBIT';
    const wanted = row.other_account === undefined ? null : names.account(row.other_account);
    if (wanted?.id === account.id) throw new LedgerError('A transfer needs two different accounts');
    const near = [addDays(row.date, -DAYS.transfer), addDays(row.date, DAYS.transfer)] as const;

    // The other statement may have shown the same transfer without saying which account it went to.
    const halves = this.files
      .openHalves(account.id, other(direction), amount, ...near)
      .filter((half) => wanted === null || half.account_id === wanted.id);
    const places = new Set(halves.map((half) => half.account_id));
    const [place] = places;
    const partner = wanted ?? (places.size === 1 && place ? (this.source(place) ?? null) : null);
    if (!partner)
      return {
        kind: 'open',
        reason:
          places.size > 1
            ? 'Transfers of this amount wait on several other accounts. Give other_account.'
            : 'The other account is not known. Import its statement, give other_account, or use another type if it is not yours.',
      };

    // Or it was entered there as money from or to an unknown place.
    const opposite: Line = { ...line, account: partner, direction: other(direction), references: [] };
    const lone = this.nearby(opposite, DAYS.transfer).filter(
      (found) => found.sides === 1 && VAGUE.has(found.type) && !found.evidence.some((e) => e.file_id === line.file.id),
    );
    const [from, to] = direction === 'DEBIT' ? [account, partner] : [partner, account];
    const posting = this.postingOf(line);
    const description = row.title ?? (row.text ? readable(row.text) : null);
    const eventId = this.context.sql.write(() => {
      const [replaced] = lone;
      if (lone.length === 1 && replaced) this.writer.cancel(replaced.id, 'Joined into a transfer');
      const methodId = row.payment_method === undefined ? null : names.method(row.payment_method).id;
      if (to.balance_kind === 'LIABILITY' && from.balance_kind === 'ASSET')
        return this.writer.payCreditCard({ id, bankId: from.id, cardId: to.id, amount, posting, methodId, description });
      return this.writer.transfer({
        id,
        fromId: from.id,
        toId: to.id,
        sent: amount,
        received: amount,
        posting,
        methodId,
        description,
        fee: null,
      });
    });
    this.files.setNamed(eventId, { title: description ?? '', rank: RANK[line.kind] });
    const [replaced] = lone;
    if (lone.length === 1 && replaced) this.files.move(replaced.id, eventId);
    this.witness(line, eventId, true);
    for (const half of nearestOfEach(halves, row.date)) this.closeHalf(half, eventId, names);
    return { kind: 'saved', eventId };
  }

  private closeHalf(half: OpenRow, eventId: string, names: Names): void {
    const file = this.files.file(half.file_id);
    if (!file) return;
    this.witness(this.read(rowSchema.parse(JSON.parse(half.row)), file, names, false), eventId, false);
    if (this.files.sums(file.id).open > 0) return;
    this.settle(file.id, false, []);
    this.fileDocument(file.id);
  }

  // Afterwards ----------------------------------------------------------------------------------------------------------------

  /** Tries the open lines again: after more files, or with decisions. */
  resolve(
    fileId: string | null,
    decisions: readonly {
      readonly file_id: string;
      readonly key: string;
      readonly change: Readonly<Record<string, unknown>> | 'drop';
    }[],
  ): Promise<{
    readonly resolved: number;
    readonly open: readonly (OpenLine & { readonly file_id: string })[];
    readonly open_total: number;
  }> {
    return this.alone(async () => {
      const names = this.known();
      const touched = new Set<string>();
      let resolved = 0;
      const changes = new Map(decisions.map((one) => [`${one.file_id} ${one.key}`, one.change]));
      for (const { file_id, key } of decisions)
        if (!this.files.openRow(file_id, key)) throw new LedgerError(`No open line ${key} in file ${file_id}`);
      const rows =
        decisions.length > 0
          ? decisions.flatMap(({ file_id, key }) => this.files.openRow(file_id, key) ?? [])
          : this.files.openRows(fileId, 1_000_000);
      const open: (OpenLine & { readonly file_id: string })[] = [];
      try {
        for (const [index, waiting] of rows.entries()) {
          if (index % TURN === TURN - 1) await breathe();
          // Another line may have taken this one along, as the other half of a transfer.
          if (!this.files.openRow(waiting.file_id, waiting.row_key)) continue;
          const file = this.files.file(waiting.file_id);
          if (!file) continue;
          touched.add(file.id);
          const change = changes.get(`${waiting.file_id} ${waiting.row_key}`);
          if (change === 'drop') {
            this.files.dropOpen(waiting.file_id, waiting.row_key);
            resolved++;
            continue;
          }
          const parsed = rowSchema.safeParse({ ...(JSON.parse(waiting.row) as object), ...change, key: waiting.row_key });
          if (!parsed.success) throw new LedgerError(`Line ${waiting.row_key}: ${z.prettifyError(parsed.error)}`);
          const row = parsed.data;
          const outcome = this.take(row, file, names);
          if (outcome.kind === 'open')
            open.push({
              file_id: file.id,
              key: row.key,
              reason: outcome.reason,
              ...(outcome.candidates && { candidates: outcome.candidates }),
            });
          else resolved++;
        }
      } finally {
        this.remembered();
      }
      for (const id of touched) {
        this.settle(id, false, []);
        this.fileDocument(id);
      }
      const still = open.filter((one) => this.files.openRow(one.file_id, one.key) !== undefined);
      return { resolved: resolved + open.length - still.length, open: still.slice(0, 40), open_total: this.files.openCount() };
    });
  }

  /** Takes back what only this file knew. A payment that another file or the owner also entered stays. */
  undo(fileId: string): Promise<{ readonly cancelled: number; readonly kept: number }> {
    return this.alone(() => {
      const file = this.files.file(fileId) ?? null;
      if (!file) throw new LedgerError('That file was not imported');
      const events = new Map<string, boolean>();
      for (const { event_id } of this.files.evidenceIn(fileId)) {
        const evidence = this.files.evidenceOf(event_id);
        const alone = evidence.some((e) => e.created === 1) && evidence.every((e) => e.file_id === fileId);
        events.set(event_id, alone);
      }
      const cancelled = this.context.sql.write(() => {
        const done: string[] = [];
        let left = [...events].filter(([, alone]) => alone).map(([id]) => id);
        // Refunds and rewards go before the purchases that they belong to.
        for (let failed: string[] = []; left.length > 0; left = failed, failed = []) {
          for (const id of left) {
            try {
              this.writer.cancel(id, `Import of ${file.name} undone`);
              done.push(id);
            } catch (error) {
              if (!(error instanceof LedgerError)) throw error;
              failed.push(id);
            }
          }
          if (failed.length === left.length) break; // Something outside this file holds on to them.
        }
        return done;
      });
      this.files.clear(fileId, cancelled);
      const account = file.account_id === null ? undefined : this.source(file.account_id);
      if (account) this.anchor(account, []);
      this.names = null;
      return { cancelled: cancelled.length, kept: events.size - cancelled.length };
    });
  }
}

/** The same half can wait in several statements that overlap. Of each file, the line of the day that is nearest. */
function nearestOfEach(halves: readonly OpenRow[], date: LocalDate): OpenRow[] {
  const apart = (half: OpenRow): number => Math.abs(daysBetween(half.date, date));
  const [best] = [...halves].sort((a, b) => apart(a) - apart(b) || (a.date < b.date ? -1 : 1));
  const files = new Map<string, OpenRow>();
  for (const half of halves) if (half.date === best?.date && !files.has(half.file_id)) files.set(half.file_id, half);
  return [...files.values()];
}

interface Raw {
  readonly id: string;
  readonly type: M.TxType;
  readonly status: M.TxStatus;
  readonly at: string;
  readonly description: string | null;
  readonly notes: string | null;
  readonly expenseId: string | null;
  readonly title: string | null;
  readonly platformId: string | null;
  readonly merchant: string | null;
  readonly sides: number;
}
const MAYBE = 'This may be a transaction that is there already. Decide: same_as its ID, or new.';
const NOTHING = { title: null, platformId: null, description: null, notes: null, categoryId: null } as const;
const brief = ({ id, type, status, date, title, merchant, days_apart }: Found): Candidate => ({
  id,
  type,
  status,
  date,
  title,
  merchant,
  days_apart,
});
