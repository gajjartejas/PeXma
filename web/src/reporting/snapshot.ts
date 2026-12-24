import type * as M from '../db/model.js';
import type { Sql } from '../db/sql.js';
import { SETTING } from '../ledger/seed.js';
import { isZone } from '../time.js';

const byId = <T extends { id: string }>(rows: readonly T[]): Map<string, T> => new Map(rows.map((row) => [row.id, row]));

function groupBy<T, V = T>(rows: readonly T[], key: (row: T) => string | null, value: (row: T) => V): Map<string, V[]> {
  const groups = new Map<string, V[]>();
  for (const row of rows) {
    const k = key(row);
    if (k === null) continue;
    const group = groups.get(k);
    if (group) group.push(value(row));
    else groups.set(k, [value(row)]);
  }
  return groups;
}

const PARENT_LINKS: ReadonlySet<M.LinkType> = new Set([
  'CASHBACK_FOR',
  'REFUND_OF',
  'REVERSAL_OF',
  'ADJUSTMENT_OF',
  'FEE_FOR',
  'TAX_ON',
]);

export type OwnerKind = 'EXPENSE' | 'ITEM' | 'TRANSACTION' | 'SOURCE';

/** The whole ledger in memory. A personal ledger is small, and one copy serves every page until something changes. */
export class Snapshot {
  readonly sources: readonly M.Source[];
  readonly methods: readonly M.MethodRow[];
  readonly categories: readonly M.CategoryRow[];
  readonly platforms: readonly M.PlatformRow[];
  readonly items: readonly M.Item[];
  readonly expenses: readonly M.Expense[];
  readonly events: readonly M.Tx[];
  readonly links: readonly M.LinkRow[];
  readonly budgets: readonly M.BudgetRow[];
  readonly recurring: readonly M.RecurringRow[];
  readonly snapshots: readonly M.SnapshotRow[];
  readonly attachments: readonly M.AttachmentRow[];
  readonly source: ReadonlyMap<string, M.Source>;
  readonly method: ReadonlyMap<string, M.MethodRow>;
  readonly category: ReadonlyMap<string, M.CategoryRow>;
  readonly platform: ReadonlyMap<string, M.PlatformRow>;
  readonly item: ReadonlyMap<string, M.Item>;
  readonly expense: ReadonlyMap<string, M.Expense>;
  readonly event: ReadonlyMap<string, M.Tx>;
  readonly attachment: ReadonlyMap<string, M.AttachmentRow>;
  readonly linksFrom: ReadonlyMap<string, M.LinkRow[]>;
  readonly linksTo: ReadonlyMap<string, M.LinkRow[]>;
  readonly eventsByExpense: ReadonlyMap<string, M.Tx[]>;
  readonly children: ReadonlyMap<string, M.CategoryRow[]>;
  readonly currency: string;
  readonly zone: string;

  constructor(sql: Sql) {
    const text = <T>(table: string, order = ''): T[] => sql.all<T>(`SELECT * FROM ${table} ${order}`);
    const balances = new Map(
      sql
        .all<{ id: string; balance: number }>(
          'SELECT payment_source_id AS id, CAST(balance_minor AS INTEGER) AS balance FROM account_balance',
        )
        .map((row) => [row.id, row.balance]),
    );
    type Pair = { owner: string; value: string };
    const pairs = (table: string, owner: string, value: string): Map<string, string[]> =>
      groupBy(
        sql.all<Pair>(`SELECT ${owner} AS owner, ${value} AS value FROM ${table}`),
        (row) => row.owner,
        (row) => row.value,
      );
    const list = <T>(map: Map<string, T[]>, id: string): T[] => map.get(id) ?? [];

    const sourceFiles = pairs('payment_source_attachment', 'payment_source_id', 'attachment_id');
    this.sources = text<M.SourceRow>('payment_source', 'ORDER BY name COLLATE NOCASE').map((row) => ({
      ...row,
      balance: balances.get(row.id) ?? row.opening_balance_minor,
      attachmentIds: list(sourceFiles, row.id),
    }));
    this.methods = text('payment_method', 'ORDER BY name COLLATE NOCASE');
    this.categories = text('category', 'ORDER BY name COLLATE NOCASE');
    this.platforms = text('platform', 'ORDER BY name COLLATE NOCASE');

    const itemCategories = pairs('item_category', 'item_id', 'category_id');
    const itemFiles = pairs('item_attachment', 'item_id', 'attachment_id');
    this.items = text<M.ItemRow>('item', 'ORDER BY name COLLATE NOCASE').map((row) => ({
      ...row,
      categoryIds: list(itemCategories, row.id),
      attachmentIds: list(itemFiles, row.id),
    }));

    const expenseCategories = pairs('expense_category', 'expense_id', 'category_id');
    const expenseFiles = pairs('expense_attachment', 'expense_id', 'attachment_id');
    const lines = groupBy(
      text<M.ExpenseItemRow>('expense_item', 'ORDER BY rowid'),
      (row) => row.expense_id,
      (row) => row,
    );
    this.expenses = text<M.ExpenseRow>('expense').map((row) => ({
      ...row,
      categoryIds: list(expenseCategories, row.id),
      lines: list(lines, row.id),
      attachmentIds: list(expenseFiles, row.id),
    }));

    const entries = groupBy(
      text<M.EntryRow>('account_entry', 'ORDER BY rowid'),
      (row) => row.transaction_id,
      (row) => row,
    );
    const labels = pairs('transaction_category', 'transaction_id', 'category_id');
    const allocations = groupBy(
      text<M.AllocationRow>('category_allocation', 'ORDER BY category_id'),
      (row) => row.transaction_id,
      (row) => row,
    );
    const valuations = groupBy(
      text<M.ValuationRow>('budget_valuation'),
      (row) => row.transaction_id,
      (row) => row,
    );
    const conversions = new Map(text<M.ConversionRow>('account_conversion').map((row) => [row.transaction_id, row]));
    const eventFiles = pairs('financial_transaction_attachment', 'financial_transaction_id', 'attachment_id');
    this.events = text<M.TxRow>('financial_transaction').map((row) => ({
      ...row,
      entries: list(entries, row.id),
      labels: list(labels, row.id),
      allocations: list(allocations, row.id),
      valuations: list(valuations, row.id),
      conversion: conversions.get(row.id) ?? null,
      attachmentIds: list(eventFiles, row.id),
    }));
    this.links = text('transaction_relationship');
    this.budgets = text('budget', 'ORDER BY name COLLATE NOCASE');
    this.recurring = text('recurring_expense', 'ORDER BY next_due_date');
    this.snapshots = text('balance_snapshot', 'ORDER BY snapshot_date DESC');
    this.attachments = text('attachment', 'ORDER BY created_at');

    this.source = byId(this.sources);
    this.method = byId(this.methods);
    this.category = byId(this.categories);
    this.platform = byId(this.platforms);
    this.item = byId(this.items);
    this.expense = byId(this.expenses);
    this.event = byId(this.events);
    this.attachment = byId(this.attachments);
    this.linksFrom = groupBy(
      this.links,
      (row) => row.source_transaction_id,
      (row) => row,
    );
    this.linksTo = groupBy(
      this.links,
      (row) => row.target_transaction_id,
      (row) => row,
    );
    this.eventsByExpense = groupBy(
      this.events,
      (row) => row.expense_id,
      (row) => row,
    );
    this.children = groupBy(
      this.categories,
      (row) => row.parent_id,
      (row) => row,
    );

    const settings = new Map(
      sql.all<{ key: string; value: string }>('SELECT key, value FROM app_setting').map((row) => [row.key, row.value]),
    );
    this.currency = settings.get(SETTING.currency) ?? 'INR';
    const zone = settings.get(SETTING.zone) ?? 'UTC';
    this.zone = isZone(zone) ? zone : 'UTC';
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

  /** The purchase behind an event: the one a reward, refund or correction points to, through a reversal if needed. */
  relatedPurchase(eventId: string, depth = 0): M.Tx | undefined {
    const event = this.event.get(eventId);
    if (!event || depth > 4) return undefined;
    if (event.type === 'PURCHASE') return event;
    const parent = this.linksFrom.get(eventId)?.find((link) => PARENT_LINKS.has(link.type));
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

/** Reloads the snapshot only when the change journal has moved. */
export class SnapshotCache {
  private cached: { readonly seq: number; readonly snapshot: Snapshot } | null = null;

  constructor(private readonly sql: Sql) {}

  get(): Snapshot {
    const seq = this.sql.one<{ seq: number }>("SELECT seq FROM sqlite_sequence WHERE name = 'sync_change'")?.seq ?? 0;
    if (this.cached?.seq !== seq) this.cached = { seq, snapshot: new Snapshot(this.sql) };
    return this.cached.snapshot;
  }
}
