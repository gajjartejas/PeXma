import type * as M from '../db/model.js';
import type { Sql, Value } from '../db/sql.js';
import { SETTING } from '../ledger/seed.js';
import { compare } from '../money.js';
import { isZone } from '../time.js';

const byId = <T extends { id: string }>(rows: readonly T[]): Map<string, T> => new Map(rows.map((row) => [row.id, row]));

const PARENT_LINKS: ReadonlySet<M.LinkType> = new Set([
  'CASHBACK_FOR',
  'REFUND_OF',
  'REVERSAL_OF',
  'ADJUSTMENT_OF',
  'FEE_FOR',
  'TAX_ON',
]);

interface IconSource {
  readonly icon: string | null;
  readonly icon_attachment_id?: string | null;
  readonly logo_attachment_id?: string | null;
}
/** A small picture for a record: the user's own one, or else one of the apps' icons by name, or an emoji. */
export interface RecordIcon {
  readonly name: string | null;
  readonly file: M.AttachmentRow | undefined;
}

export type OwnerKind = 'EXPENSE' | 'ITEM' | 'TRANSACTION' | 'SOURCE';

/** Shared by the many records without files, conversions and so on. */
const NONE: readonly never[] = [];

/** The date that decides an event's period. */
export const when = (event: Pick<M.Tx, 'posted_date' | 'transaction_date'>): string =>
  event.posted_date ?? event.transaction_date;
export const newest = (a: M.Tx, b: M.Tx): number => compare(when(b), when(a)) || compare(a.id, b.id);

/** Adds to the list under a key. Most lists hold one value, so each starts as exactly that. */
function add<T>(lists: Map<string, readonly T[]>, key: string, value: T): void {
  const list = lists.get(key);
  lists.set(key, list ? [...list, value] : [value]);
}

/** Takes a value out from under a key, and the key with the last one. */
function drop<T>(lists: Map<string, readonly T[]>, key: string, gone: (value: T) => boolean): void {
  const left = (lists.get(key) ?? []).filter((value) => !gone(value));
  if (left.length > 0) lists.set(key, left);
  else lists.delete(key);
}

/** With this many changes, reading everything again is quicker. */
const MANY = 20_000;
/** SQLite accepts this many values in one statement on every build. */
const MAX_VALUES = 900;

/**
 * The ledger in memory, so that one copy serves every page. {@link update} brings it up to date by reading the records
 * that the change journal lists. Text that repeats on thousands of records, such as an account's ID, is kept once, and
 * the audit history stays in the database.
 */
export class Snapshot {
  sources: readonly M.Source[] = NONE;
  methods: readonly M.MethodRow[] = NONE;
  categories: readonly M.CategoryRow[] = NONE;
  platforms: readonly M.PlatformRow[] = NONE;
  items: readonly M.Item[] = NONE;
  budgets: readonly M.BudgetRow[] = NONE;
  recurring: readonly M.RecurringRow[] = NONE;
  snapshots: readonly M.SnapshotRow[] = NONE;
  attachments: readonly M.AttachmentRow[] = NONE;
  /** Newest first, by the date that decides an event's period, then by ID. */
  events: readonly M.Tx[] = NONE;

  source: ReadonlyMap<string, M.Source> = new Map();
  method: ReadonlyMap<string, M.MethodRow> = new Map();
  category: ReadonlyMap<string, M.CategoryRow> = new Map();
  platform: ReadonlyMap<string, M.PlatformRow> = new Map();
  item: ReadonlyMap<string, M.Item> = new Map();
  attachment: ReadonlyMap<string, M.AttachmentRow> = new Map();
  children: ReadonlyMap<string, readonly M.CategoryRow[]> = new Map();
  currency = 'INR';
  zone = 'UTC';

  private readonly allExpenses = new Map<string, M.Expense>();
  private readonly allEvents = new Map<string, M.Tx>();
  private readonly allLinks = new Map<string, M.Link>();
  private readonly from = new Map<string, readonly M.Link[]>();
  private readonly to = new Map<string, readonly M.Link[]>();
  private readonly byExpense = new Map<string, readonly M.Tx[]>();
  /** Posted credits minus posted debits, by account. */
  private readonly net = new Map<string, number>();
  private readonly texts = new Map<string, string>();
  private readonly lists = new Map<string, readonly string[]>();

  constructor(private readonly sql: Sql) {
    for (const expense of this.readExpenses()) this.allExpenses.set(expense.id, expense);
    const events = this.readEvents().sort(newest);
    for (const event of events) this.putEvent(event);
    for (const link of this.readLinks()) this.putLink(link);
    this.events = events;
    this.readFew(null);
  }

  get expenses(): MapIterator<M.Expense> {
    return this.allExpenses.values();
  }
  get expense(): ReadonlyMap<string, M.Expense> {
    return this.allExpenses;
  }
  get event(): ReadonlyMap<string, M.Tx> {
    return this.allEvents;
  }
  get linksFrom(): ReadonlyMap<string, readonly M.Link[]> {
    return this.from;
  }
  get linksTo(): ReadonlyMap<string, readonly M.Link[]> {
    return this.to;
  }
  get eventsByExpense(): ReadonlyMap<string, readonly M.Tx[]> {
    return this.byExpense;
  }

  /** Reads again what changed after a place in the journal. Returns false when there is too much of it. */
  update(since: number): boolean {
    const changes = this.sql.all<{ kind: string; id: string }>(
      "SELECT kind, record_id AS id FROM sync_change WHERE seq > ? AND kind <> 'audit' LIMIT ?",
      since,
      MANY,
    );
    if (changes.length === MANY) return false;
    const changed = new Map<string, Set<string>>();
    for (const { kind, id } of changes) changed.set(kind, (changed.get(kind) ?? new Set()).add(id));
    const ids = (kind: string): string[] => [...(changed.get(kind) ?? [])];

    for (const id of ids('expense')) this.allExpenses.delete(id);
    for (const expense of this.readExpenses(ids('expense'))) this.allExpenses.set(expense.id, expense);

    const old = changed.get('transaction');
    if (old) {
      for (const id of old) this.dropEvent(id);
      const fresh = this.readEvents([...old]).sort(newest);
      for (const event of fresh) this.putEvent(event);
      const events: M.Tx[] = [];
      let next = 0;
      for (const event of this.events) {
        if (old.has(event.id)) continue;
        for (let f = fresh[next]; f && newest(f, event) < 0; f = fresh[++next]) events.push(f);
        events.push(event);
      }
      this.events = [...events, ...fresh.slice(next)];
      for (const { expense_id: id } of fresh)
        if (id !== null) this.byExpense.set(id, [...(this.byExpense.get(id) ?? [])].sort(newest));
    }

    for (const id of ids('relationship')) {
      const link = this.allLinks.get(id);
      if (!link) continue;
      this.allLinks.delete(id);
      drop(this.from, link.source_transaction_id, (other) => other.id === id);
      drop(this.to, link.target_transaction_id, (other) => other.id === id);
    }
    for (const link of this.readLinks(ids('relationship'))) this.putLink(link);
    this.readFew(new Set(changed.keys()));
    return true;
  }

  // Reading ----------------------------------------------------------------------------------------------------------------

  /** The rows of a table, or those that belong to these IDs. */
  private *rows<T extends Value[]>(table: string, columns: string, key: string, ids: readonly string[] | undefined): Iterable<T> {
    if (ids === undefined) yield* this.sql.each<T>(`SELECT ${columns} FROM ${table} ORDER BY rowid`);
    else
      for (let at = 0; at < ids.length; at += MAX_VALUES) {
        const part = ids.slice(at, at + MAX_VALUES);
        yield* this.sql.each<T>(
          `SELECT ${columns} FROM ${table} WHERE ${key} IN (${part.map(() => '?').join(', ')}) ORDER BY rowid`,
          ...part,
        );
      }
  }

  private shared<T extends string | null>(text: T): T {
    if (text === null) return text;
    const known = this.texts.get(text);
    if (known === undefined) this.texts.set(text, text);
    return (known as T | undefined) ?? text;
  }

  /** The values that belong to each owner. Categories repeat, so a list of one is kept once for all its owners. */
  private pairs(
    table: string,
    owner: string,
    value: string,
    ids?: readonly string[],
    repeats = false,
  ): Map<string, readonly string[]> {
    const found = new Map<string, readonly string[]>();
    for (const [id, text] of this.rows<[string, string]>(table, `${owner}, ${value}`, owner, ids)) {
      if (!repeats || found.has(id)) {
        add(found, id, repeats ? this.shared(text) : text);
        continue;
      }
      let one = this.lists.get(text);
      if (!one) {
        one = [this.shared(text)];
        this.lists.set(text, one);
      }
      found.set(id, one);
    }
    return found;
  }

  private readExpenses(ids?: readonly string[]): M.Expense[] {
    const categories = this.pairs('expense_category', 'expense_id', 'category_id', ids, true);
    const files = this.pairs('expense_attachment', 'expense_id', 'attachment_id', ids);
    const lines = new Map<string, readonly M.ExpenseLine[]>();
    type Line = [string, string, number, number | null, string | null, number | null, string | null];
    const lineColumns = 'expense_id, item_id, quantity, unit_price_minor, currency, discount_minor, notes';
    for (const [id, item, quantity, price, currency, discount, notes] of this.rows<Line>(
      'expense_item',
      lineColumns,
      'expense_id',
      ids,
    ))
      add(lines, id, {
        item_id: this.shared(item),
        quantity,
        unit_price_minor: price,
        currency: this.shared(currency),
        discount_minor: discount,
        notes,
      });
    const found: M.Expense[] = [];
    type Row = [
      string,
      string,
      string,
      string | null,
      M.Frequency | null,
      M.Predictability | null,
      M.Necessity | null,
      string | null,
      M.ExpenseStatus,
      number | null,
      string | null,
    ];
    const columns =
      'id, title, date, platform_id, frequency, predictability, necessity, description, status, is_subscription, archived_at';
    for (const [
      id,
      title,
      date,
      platform,
      frequency,
      predictability,
      necessity,
      description,
      status,
      subscription,
      archived,
    ] of this.rows<Row>('expense', columns, 'id', ids))
      found.push({
        id,
        title,
        date: this.shared(date),
        platform_id: this.shared(platform),
        frequency: this.shared(frequency),
        predictability: this.shared(predictability),
        necessity: this.shared(necessity),
        description,
        status: this.shared(status),
        is_subscription: subscription,
        archived_at: archived,
        categoryIds: categories.get(id) ?? NONE,
        lines: lines.get(id) ?? NONE,
        attachmentIds: files.get(id) ?? NONE,
      });
    return found;
  }

  private readEvents(ids?: readonly string[]): M.Tx[] {
    const key = 'transaction_id';
    const entries = new Map<string, readonly M.Entry[]>();
    type Entry = [string, string, M.Direction, number, string, string | null];
    const entryColumns = `${key}, payment_source_id, direction, amount_minor, currency, payment_method_id`;
    for (const [id, source, direction, amount, currency, method] of this.rows<Entry>('account_entry', entryColumns, key, ids))
      add(entries, id, {
        payment_source_id: this.shared(source),
        direction: this.shared(direction),
        amount_minor: amount,
        currency: this.shared(currency),
        payment_method_id: this.shared(method),
      });
    const allocations = new Map<string, readonly M.Allocation[]>();
    for (const [id, category, currency, amount] of this.rows<[string, string, string, number]>(
      'category_allocation',
      `${key}, category_id, currency, amount_minor`,
      key,
      ids,
    ))
      add(allocations, id, { category_id: this.shared(category), currency: this.shared(currency), amount_minor: amount });
    const valuations = new Map<string, readonly M.Valuation[]>();
    for (const [id, currency, status, equivalent] of this.rows<[string, string, M.Valuation['status'], number | null]>(
      'budget_valuation',
      `${key}, budget_currency, status, equivalent_minor`,
      key,
      ids,
    ))
      add(valuations, id, { budget_currency: this.shared(currency), status: this.shared(status), equivalent_minor: equivalent });
    const conversions = new Map<string, M.ConversionRow>();
    for (const row of ids === undefined || ids.length > 0
      ? this.sql.all<M.ConversionRow>('SELECT * FROM account_conversion')
      : [])
      conversions.set(row.transaction_id, row);
    const labels = this.pairs('transaction_category', key, 'category_id', ids, true);
    const files = this.pairs('financial_transaction_attachment', 'financial_transaction_id', 'attachment_id', ids);

    const found: M.Tx[] = [];
    type Row = [
      string,
      string | null,
      M.TxType,
      M.TxStatus,
      number,
      string,
      string,
      string | null,
      string | null,
      string | null,
      string | null,
      string,
      string | null,
    ];
    const columns =
      'id, external_transaction_id, type, status, amount_minor, currency, transaction_date, posted_date, expense_id, description, notes, created_at, archived_at';
    for (const [
      id,
      external,
      type,
      status,
      amount,
      currency,
      date,
      posted,
      expenseId,
      description,
      notes,
      created,
      archived,
    ] of this.rows<Row>('financial_transaction', columns, 'id', ids)) {
      const expense = expenseId === null ? undefined : this.allExpenses.get(expenseId);
      found.push({
        id,
        external_transaction_id: external,
        type: this.shared(type),
        status: this.shared(status),
        amount_minor: amount,
        currency: this.shared(currency),
        transaction_date: date,
        posted_date: posted === date ? date : posted,
        expense_id: expense?.id ?? expenseId,
        description: expense?.title === description ? expense.title : description,
        notes,
        created_at: created === date ? date : created,
        archived_at: archived,
        entries: entries.get(id) ?? NONE,
        labels: labels.get(id) ?? NONE,
        allocations: [...(allocations.get(id) ?? NONE)].sort((a, b) => compare(a.category_id, b.category_id)),
        valuations: valuations.get(id) ?? NONE,
        conversion: conversions.get(id) ?? null,
        attachmentIds: files.get(id) ?? NONE,
      });
    }
    return found;
  }

  private readLinks(ids?: readonly string[]): M.Link[] {
    const found: M.Link[] = [];
    for (const [id, source, target, type, description] of this.rows<[string, string, string, M.LinkType, string | null]>(
      'transaction_relationship',
      'id, source_transaction_id, target_transaction_id, type, description',
      'id',
      ids,
    ))
      found.push({ id, source_transaction_id: source, target_transaction_id: target, type: this.shared(type), description });
    return found;
  }

  private putLink(link: M.Link): void {
    this.allLinks.set(link.id, link);
    add(this.from, link.source_transaction_id, link);
    add(this.to, link.target_transaction_id, link);
  }

  private putEvent(event: M.Tx): void {
    this.allEvents.set(event.id, event);
    if (event.expense_id !== null) add(this.byExpense, event.expense_id, event);
    this.count(event, 1);
  }

  private dropEvent(id: string): void {
    const event = this.allEvents.get(id);
    if (!event) return;
    this.allEvents.delete(id);
    if (event.expense_id !== null) drop(this.byExpense, event.expense_id, (other) => other.id === id);
    this.count(event, -1);
  }

  private count(event: M.Tx, times: 1 | -1): void {
    if (event.status !== 'POSTED') return;
    for (const { payment_source_id: id, direction, amount_minor: amount } of event.entries)
      this.net.set(id, (this.net.get(id) ?? 0) + times * (direction === 'CREDIT' ? amount : -amount));
  }

  /** Reads the kinds of record that stay few: all of them, or those with a change. */
  private readFew(changed: ReadonlySet<string> | null): void {
    const has = (...kinds: string[]): boolean => changed === null || kinds.some((kind) => changed.has(kind));
    const all = <T>(table: string, order = ''): T[] => this.sql.all<T>(`SELECT * FROM ${table} ${order}`);
    const byName = 'ORDER BY name COLLATE NOCASE';
    if (has('payment_source', 'transaction')) {
      const files = this.pairs('payment_source_attachment', 'payment_source_id', 'attachment_id');
      this.sources = all<M.SourceRow>('payment_source', byName).map((row) => ({
        ...row,
        balance: row.opening_balance_minor + (row.balance_kind === 'ASSET' ? 1 : -1) * (this.net.get(row.id) ?? 0),
        attachmentIds: files.get(row.id) ?? NONE,
      }));
      this.source = byId(this.sources);
    }
    if (has('payment_method')) {
      this.methods = all('payment_method', byName);
      this.method = byId(this.methods);
    }
    if (has('category')) {
      this.categories = all('category', byName);
      this.category = byId(this.categories);
      const children = new Map<string, readonly M.CategoryRow[]>();
      for (const row of this.categories) if (row.parent_id !== null) add(children, row.parent_id, row);
      this.children = children;
    }
    if (has('platform')) {
      this.platforms = all('platform', byName);
      this.platform = byId(this.platforms);
    }
    if (has('item')) {
      const categories = this.pairs('item_category', 'item_id', 'category_id');
      const files = this.pairs('item_attachment', 'item_id', 'attachment_id');
      this.items = all<M.ItemRow>('item', byName).map((row) => ({
        ...row,
        categoryIds: categories.get(row.id) ?? NONE,
        attachmentIds: files.get(row.id) ?? NONE,
      }));
      this.item = byId(this.items);
    }
    if (has('budget')) this.budgets = all('budget', byName);
    if (has('recurring')) this.recurring = all('recurring_expense', 'ORDER BY next_due_date');
    if (has('snapshot')) this.snapshots = all('balance_snapshot', 'ORDER BY snapshot_date DESC');
    if (has('attachment')) {
      this.attachments = all('attachment', 'ORDER BY created_at');
      this.attachment = byId(this.attachments);
    }
    if (has('setting')) {
      const settings = new Map(all<{ key: string; value: string }>('app_setting').map((row) => [row.key, row.value]));
      this.currency = settings.get(SETTING.currency) ?? 'INR';
      const zone = settings.get(SETTING.zone) ?? 'UTC';
      this.zone = isZone(zone) ? zone : 'UTC';
    }
  }

  // Looking up ---------------------------------------------------------------------------------------------------------------

  /** The events from one moment up to, but not including, another, newest first. Finding them does not read the others. */
  eventsBetween(start: string, end: string): readonly M.Tx[] {
    // Newest first: the first event before a moment is also where the later ones stop.
    const firstBefore = (moment: string): number => {
      let low = 0;
      let high = this.events.length;
      while (low < high) {
        const middle = (low + high) >>> 1;
        if (when(this.events[middle] as M.Tx) < moment) high = middle;
        else low = middle + 1;
      }
      return low;
    };
    return this.events.slice(firstBefore(end), firstBefore(start));
  }

  /** A category and everything beneath it. */
  withDescendants(categoryId: string): Set<string> {
    const found = new Set([categoryId]);
    for (const id of found) for (const child of this.children.get(id) ?? []) found.add(child.id);
    return found;
  }

  ancestors(categoryId: string): M.CategoryRow[] {
    const found: M.CategoryRow[] = [];
    let parent = this.category.get(categoryId)?.parent_id ?? null;
    while (parent !== null && !found.some((row) => row.id === parent)) {
      const row = this.category.get(parent);
      if (!row) break;
      found.push(row);
      parent = row.parent_id;
    }
    return found;
  }

  /** “Shopping › Electronics” */
  categoryPath(categoryId: string): string {
    const row = this.category.get(categoryId);
    return row
      ? [
          ...this.ancestors(categoryId)
            .map((c) => c.name)
            .reverse(),
          row.name,
        ].join(' › ')
      : 'Uncategorized';
  }

  categoryName(categoryId: string | null): string {
    return (categoryId === null ? undefined : this.category.get(categoryId)?.name) ?? 'Uncategorized';
  }

  /** The icon that someone gave a record, or null when it has none. */
  iconOf(row: IconSource | undefined): RecordIcon | null {
    const file = this.attachment.get(row?.icon_attachment_id ?? row?.logo_attachment_id ?? '');
    return row && (file || row.icon !== null) ? { name: row.icon, file } : null;
  }

  /** What stands for an expense in lists: the icon that its merchant has, or else that of its category. */
  iconOfExpense(expense: M.Expense | undefined, categoryId = expense?.categoryIds[0]): RecordIcon | null {
    return this.iconOf(this.platform.get(expense?.platform_id ?? '')) ?? this.iconOf(this.category.get(categoryId ?? ''));
  }

  /** What stands for an item: its own icon, its first photo, or the icon of its category. */
  iconOfItem(item: M.Item | undefined): RecordIcon | null {
    const photo = item?.attachmentIds.flatMap((id) => this.attachment.get(id) ?? []).find((file) => file.type === 'IMAGE');
    return (
      this.iconOf(item) ?? (photo ? { name: null, file: photo } : this.iconOf(this.category.get(item?.categoryIds[0] ?? '')))
    );
  }

  /** Links from a reward, refund, correction or charge to what it belongs to. */
  parentLinks(eventId: string): readonly M.Link[] {
    return (this.linksFrom.get(eventId) ?? NONE).filter((link) => PARENT_LINKS.has(link.type));
  }

  /** The purchase behind an event: the one a reward, refund or correction points to, through a reversal if needed. */
  relatedPurchase(eventId: string, depth = 0): M.Tx | undefined {
    const event = this.event.get(eventId);
    if (!event || depth > 4) return undefined;
    if (event.type === 'PURCHASE') return event;
    const [parent] = this.parentLinks(eventId);
    return parent && this.relatedPurchase(parent.target_transaction_id, depth + 1);
  }

  effectiveExpense(event: M.Tx): M.Expense | undefined {
    const own = event.expense_id === null ? undefined : this.expense.get(event.expense_id);
    if (own) return own;
    const expenseId = this.relatedPurchase(event.id)?.expense_id;
    return expenseId ? this.expense.get(expenseId) : undefined;
  }

  attachmentIds(kind: OwnerKind, id: string): readonly string[] {
    const owner = { EXPENSE: this.expense, ITEM: this.item, TRANSACTION: this.event, SOURCE: this.source }[kind].get(id);
    return owner?.attachmentIds ?? [];
  }
}

/** Keeps one snapshot and brings it up to date when the change journal has moved. */
export class SnapshotCache {
  private cached: { seq: number; snapshot: Snapshot } | null = null;

  constructor(private readonly sql: Sql) {}

  get(): Snapshot {
    const seq = this.sql.one<{ seq: number }>("SELECT seq FROM sqlite_sequence WHERE name = 'sync_change'")?.seq ?? 0;
    if (this.cached?.seq === seq) return this.cached.snapshot;
    const known = this.cached;
    // Forgotten until it is whole again, so a failure halfway leads to a fresh start and the old copy can be freed.
    this.cached = null;
    const snapshot = known?.snapshot.update(known.seq) ? known.snapshot : new Snapshot(this.sql);
    this.cached = { seq, snapshot };
    return snapshot;
  }
}
