import * as M from '../db/model.js';
import { isCurrencyCode, MAX_SAFE_MINOR, type Share } from '../money.js';
import { addDays, addMonths, type Instant, isZone, type LocalDate } from '../time.js';
import {
  type Classification,
  clean,
  flag,
  type IconDraft,
  type ItemDraft,
  type NewAttachment,
  newId,
  WriterBase,
} from './core.js';
import { SETTING, UNKNOWN_METHOD_ID } from './seed.js';

export interface SourceDraft {
  readonly id: string;
  readonly name: string;
  readonly type: M.SourceType;
  readonly currency: string;
  readonly openingBalance: number;
  readonly institution: string | null;
  readonly lastFour: string | null;
  readonly creditLimit: number | null;
  readonly billDay: number | null;
  readonly dueDay: number | null;
  readonly description: string | null;
  readonly status: M.SourceStatus;
  readonly icon?: IconDraft;
}
export interface ExpenseEdit {
  readonly expenseId: string;
  readonly title: string;
  readonly date: LocalDate;
  readonly platformId: string | null;
  readonly newPlatform: { readonly id: string; readonly name: string } | null;
  readonly categoryIds: readonly string[];
  readonly classification: Classification | null;
  readonly isSubscription: boolean | null;
  readonly description: string | null;
  readonly status: M.ExpenseStatus;
}
export interface BudgetDraft {
  readonly id: string;
  readonly name: string;
  readonly amount: number;
  readonly currency: string;
  readonly categoryId: string | null;
  readonly timeZone: string;
  readonly period: M.BudgetPeriod;
  readonly startDate: LocalDate;
  readonly endDate: LocalDate | null;
  readonly isActive: boolean;
}
export interface RecurringDraft {
  readonly id: string;
  readonly expenseId: string;
  readonly amount: number;
  readonly currency: string;
  readonly frequency: M.Frequency;
  readonly customDays: number | null;
  readonly startDate: LocalDate;
  readonly endDate: LocalDate | null;
  readonly nextDueDate: LocalDate;
  readonly sourceId: string | null;
  readonly autoRenewal: boolean | null;
  readonly status: M.RecurringStatus;
  readonly reminderDays: number | null;
}
export interface TemplateDraft {
  readonly id: string;
  readonly title: string;
  readonly platformId: string | null;
  readonly categoryIds: readonly string[];
  readonly classification: Classification | null;
  readonly isSubscription: boolean | null;
}

export type Archivable = 'payment_source' | 'payment_method' | 'category' | 'platform' | 'item' | 'budget' | 'expense';
const ARCHIVE_ENTITY: Readonly<Record<Archivable, string>> = {
  payment_source: M.ENTITY.source,
  payment_method: M.ENTITY.method,
  category: M.ENTITY.category,
  platform: M.ENTITY.platform,
  item: M.ENTITY.item,
  budget: M.ENTITY.budget,
  expense: M.ENTITY.expense,
};

export type AttachmentOwner = { readonly kind: 'EXPENSE' | 'ITEM' | 'TRANSACTION' | 'SOURCE'; readonly id: string };
export const OWNER = {
  EXPENSE: { table: 'expense_attachment', column: 'expense_id', entity: M.ENTITY.expense },
  ITEM: { table: 'item_attachment', column: 'item_id', entity: M.ENTITY.item },
  TRANSACTION: { table: 'financial_transaction_attachment', column: 'financial_transaction_id', entity: M.ENTITY.transaction },
  SOURCE: { table: 'payment_source_attachment', column: 'payment_source_id', entity: M.ENTITY.source },
} as const;

const SPENDING_TYPES = "'PURCHASE','CASHBACK','TAX','BANK_FEE','FOREX_FEE','REFUND','REVERSAL','INTEREST','ADJUSTMENT'";

export function nextDue(from: LocalDate, frequency: M.Frequency, customDays: number | null): LocalDate {
  switch (frequency) {
    case 'ONE_TIME':
      return from;
    case 'DAILY':
      return addDays(from, 1);
    case 'WEEKLY':
      return addDays(from, 7);
    case 'MONTHLY':
      return addMonths(from, 1);
    case 'QUARTERLY':
      return addMonths(from, 3);
    case 'HALF_YEARLY':
      return addMonths(from, 6);
    case 'YEARLY':
      return addMonths(from, 12);
    case 'CUSTOM':
      return addDays(from, customDays ?? 1);
  }
}

/** Accounts, methods, catalog, expenses, budgets, schedules and files, each with its audit row. Mirrors RecordsWriter.kt. */
export abstract class RecordsWriter extends WriterBase {
  protected abstract setAllocations(transactionId: string, currency: string, shares: readonly Share[], at: Instant): void;
  protected abstract reallocateDependents(purchaseId: string, at: Instant): void;

  private requireName(text: string, message = 'Enter a name'): string {
    return clean(text) ?? this.fail(message);
  }

  // Accounts and methods -----------------------------------------------------------------------------------------------

  saveSource(draft: SourceDraft): string {
    return this.write(() => {
      const name = this.requireName(draft.name);
      this.checkCurrency(draft.currency);
      if (Math.abs(draft.openingBalance) > MAX_SAFE_MINOR) this.fail('Opening balance is too large');
      const lastFour = clean(draft.lastFour);
      if (draft.type === 'CREDIT_CARD') {
        if (!/^\d{4}$/.test(lastFour ?? '')) this.fail('Enter the final four card digits only');
      } else if (lastFour !== null && !/^\d{2,4}$/.test(lastFour)) {
        this.fail('Enter only the final digits of the account number');
      }
      for (const day of [draft.billDay, draft.dueDay])
        if (day !== null && !(day >= 1 && day <= 31)) this.fail('Use a day from 1 to 31');
      if (draft.creditLimit !== null && (draft.creditLimit < 0 || draft.creditLimit > MAX_SAFE_MINOR))
        this.fail('Enter a valid credit limit');
      const at = this.clock();
      const kind = draft.type === 'CREDIT_CARD' ? 'LIABILITY' : 'ASSET';
      const row = {
        name,
        type: draft.type,
        institution_name: clean(draft.institution),
        masked_number: lastFour,
        currency: draft.currency,
        opening_balance_minor: draft.openingBalance,
        credit_limit_minor: draft.creditLimit,
        bill_date: draft.billDay,
        bill_payment_due_date: draft.dueDay,
        description: clean(draft.description),
        status: draft.status,
        ...this.iconColumns(draft.icon, 'icon_attachment_id', at),
        updated_at: at,
      };
      const existing = this.find<M.SourceRow>('payment_source', draft.id);
      if (!existing) {
        this.sql.insert('payment_source', { id: draft.id, balance_kind: kind, ...row, created_at: at, archived_at: null });
        this.audit(M.ENTITY.source, draft.id, 'CREATED', {
          next: { name, type: draft.type, currency: draft.currency, openingBalanceMinor: draft.openingBalance },
        });
        return draft.id;
      }
      if (this.hasHistory(draft.id)) {
        if (existing.currency !== draft.currency) this.fail('The currency is fixed once the account has entries');
        if (existing.balance_kind !== kind)
          this.fail('The account type cannot switch between funds held and amount owed once it has entries');
        if (existing.opening_balance_minor !== draft.openingBalance) {
          this.fail('The opening balance is fixed once the account has entries. Record an adjustment instead.');
        }
      }
      this.sql.update('payment_source', draft.id, { ...row, balance_kind: kind });
      this.audit(M.ENTITY.source, draft.id, 'UPDATED', {
        previous: {
          name: existing.name,
          status: existing.status,
          billDay: existing.bill_date,
          dueDay: existing.bill_payment_due_date,
        },
        next: { name, status: draft.status, billDay: draft.billDay, dueDay: draft.dueDay },
      });
      return draft.id;
    });
  }

  hasHistory(sourceId: string): boolean {
    return (
      this.sql.one(
        'SELECT 1 FROM account_entry WHERE payment_source_id = ? UNION ALL SELECT 1 FROM balance_snapshot WHERE payment_source_id = ? LIMIT 1',
        sourceId,
        sourceId,
      ) !== undefined
    );
  }

  addSnapshot(draft: {
    readonly id: string;
    readonly sourceId: string;
    readonly balance: number;
    readonly at: Instant;
    readonly note: string | null;
  }): void {
    this.write(() => {
      const source = this.find<M.SourceRow>('payment_source', draft.sourceId) ?? this.fail('Choose an account');
      if (this.find('balance_snapshot', draft.id)) return;
      if (Math.abs(draft.balance) > MAX_SAFE_MINOR) this.fail('Balance is too large');
      if (this.sql.one('SELECT 1 FROM balance_snapshot WHERE payment_source_id = ? AND snapshot_date = ?', source.id, draft.at)) {
        this.fail('A snapshot already exists for that moment');
      }
      const at = this.clock();
      this.sql.insert('balance_snapshot', {
        id: draft.id,
        payment_source_id: source.id,
        balance_minor: draft.balance,
        currency: source.currency,
        snapshot_date: draft.at,
        description: clean(draft.note),
        created_at: at,
        updated_at: at,
      });
      this.audit(M.ENTITY.snapshot, draft.id, 'CREATED', {
        next: { sourceId: source.id, balanceMinor: draft.balance, snapshotDate: draft.at },
        note: 'Observed balance recorded; no ledger movement',
      });
    });
  }

  saveMethod(draft: {
    readonly id: string;
    readonly name: string;
    readonly type: M.MethodType;
    readonly icon?: IconDraft;
  }): string {
    return this.write(() => {
      const name = this.requireName(draft.name);
      const at = this.clock();
      const icon = this.iconColumns(draft.icon, 'icon_attachment_id', at);
      const existing = this.find<M.MethodRow>('payment_method', draft.id);
      if (!existing) {
        this.sql.insert('payment_method', {
          id: draft.id,
          name,
          type: draft.type,
          ...icon,
          created_at: at,
          updated_at: at,
          archived_at: null,
        });
        this.audit(M.ENTITY.method, draft.id, 'CREATED', { next: { name, type: draft.type } });
        return draft.id;
      }
      if (draft.id === UNKNOWN_METHOD_ID && draft.type !== 'UNKNOWN') this.fail('The Unknown method keeps its type');
      this.sql.update('payment_method', draft.id, { name, type: draft.type, ...icon, updated_at: at });
      this.audit(M.ENTITY.method, draft.id, 'UPDATED', {
        previous: { name: existing.name, type: existing.type },
        next: { name, type: draft.type },
      });
      return draft.id;
    });
  }

  /** Archiving hides a record from choices and browsing. Posted money keeps its effect. */
  setArchived(table: Archivable, id: string, archived: boolean): void {
    this.write(() => {
      if (archived && id === UNKNOWN_METHOD_ID)
        this.fail('The Unknown method is used when a method is not recorded and cannot be archived');
      if (!this.find(table, id)) this.fail('That record no longer exists');
      const at = this.clock();
      this.sql.update(table, id, { archived_at: archived ? at : null, updated_at: at });
      this.audit(
        ARCHIVE_ENTITY[table],
        id,
        archived ? 'ARCHIVED' : 'RESTORED',
        table === 'expense' ? { note: archived ? 'Hidden from browsing; posted totals unchanged' : 'Restored to browsing' } : {},
      );
    });
  }

  /** What to store for an icon. Nothing when the form did not ask, so that the record keeps the one it has. */
  private iconColumns(icon: IconDraft | undefined, pictures: 'icon_attachment_id' | 'logo_attachment_id', at: Instant): object {
    if (!icon) return {};
    if (!icon.picture) return { icon: icon.name, [pictures]: icon.attachmentId };
    this.insertAttachment(icon.picture, at);
    return { icon: null, [pictures]: icon.picture.id };
  }

  // Categories, merchants and items ------------------------------------------------------------------------------------

  saveCategory(draft: {
    readonly id: string;
    readonly name: string;
    readonly type: M.CategoryType;
    readonly parentId: string | null;
    readonly icon?: IconDraft;
    readonly description: string | null;
  }): string {
    return this.write(() => {
      const name = this.requireName(draft.name);
      if (draft.parentId === draft.id) this.fail('A category cannot be its own parent');
      const seen = new Set<string>();
      for (let current = draft.parentId; current !== null && !seen.has(current); ) {
        if (current === draft.id) this.fail('That parent sits under this category');
        seen.add(current);
        const parent = this.find<M.CategoryRow>('category', current) ?? this.fail('That parent no longer exists');
        current = parent.parent_id;
      }
      const at = this.clock();
      const row = {
        name,
        parent_id: draft.parentId,
        type: draft.type,
        ...this.iconColumns(draft.icon, 'icon_attachment_id', at),
        description: clean(draft.description),
        updated_at: at,
      };
      const existing = this.find<M.CategoryRow>('category', draft.id);
      if (existing) this.sql.update('category', draft.id, row);
      else this.sql.insert('category', { id: draft.id, ...row, color: null, created_at: at, archived_at: null });
      this.audit(M.ENTITY.category, draft.id, existing ? 'UPDATED' : 'CREATED', {
        ...(existing && { previous: { name: existing.name, parentId: existing.parent_id } }),
        next: { name, parentId: draft.parentId },
      });
      return draft.id;
    });
  }

  savePlatform(draft: {
    readonly id: string;
    readonly name: string;
    readonly website: string | null;
    readonly description: string | null;
    readonly icon?: IconDraft;
  }): string {
    return this.write(() => {
      const name = this.requireName(draft.name);
      const at = this.clock();
      const row = {
        name,
        website: clean(draft.website),
        description: clean(draft.description),
        updated_at: at,
        ...this.iconColumns(draft.icon, 'logo_attachment_id', at),
      };
      const existing = this.find<M.PlatformRow>('platform', draft.id);
      if (existing) this.sql.update('platform', draft.id, row);
      else this.sql.insert('platform', { id: draft.id, ...row, created_at: at, archived_at: null });
      this.audit(M.ENTITY.platform, draft.id, existing ? 'UPDATED' : 'CREATED', {
        ...(existing && { previous: { name: existing.name, website: existing.website } }),
        next: { name, website: row.website },
      });
      return draft.id;
    });
  }

  saveItem(draft: ItemDraft): string {
    return this.write(() => {
      const at = this.clock();
      const existing = this.find<M.ItemRow>('item', draft.id);
      if (!existing) {
        this.insertItem(draft, at);
        return draft.id;
      }
      this.sql.update('item', draft.id, this.itemColumns(draft, at));
      this.sql.run('DELETE FROM item_category WHERE item_id = ?', draft.id);
      this.itemParts(draft, at);
      this.audit(M.ENTITY.item, draft.id, 'UPDATED', {
        previous: { name: existing.name, category: existing.category },
        next: { name: draft.name.trim(), category: draft.category },
      });
      return draft.id;
    });
  }

  protected insertItem(draft: ItemDraft, at: Instant): void {
    this.sql.insert('item', { id: draft.id, quantity: 1, ...this.itemColumns(draft, at), created_at: at, archived_at: null });
    this.itemParts(draft, at);
    this.audit(M.ENTITY.item, draft.id, 'CREATED', { next: { name: draft.name.trim(), category: draft.category } });
  }

  private itemColumns(draft: ItemDraft, at: Instant): object {
    if (draft.weight !== null && !(draft.weight > 0)) this.fail('Weight must be above zero');
    if (draft.size !== null && !(draft.size > 0)) this.fail('Size must be above zero');
    if (draft.weight !== null && draft.weightUnit === null) this.fail('Choose a unit for the weight');
    if (draft.size !== null && draft.sizeUnit === null) this.fail('Choose a unit for the size');
    return {
      name: this.requireName(draft.name, 'Enter an item name'),
      company: clean(draft.company),
      category: draft.category,
      weight: draft.weight,
      weight_unit: draft.weight === null ? null : draft.weightUnit,
      size: draft.size,
      size_unit: draft.size === null ? null : draft.sizeUnit,
      is_virtual: ['DIGITAL', 'SERVICE', 'FINANCIAL'].includes(draft.category) ? 1 : 0,
      ...draft.classification,
      description: clean(draft.description),
      valid_until: draft.validUntil,
      ...(draft.icon && { icon: draft.icon.name }),
      updated_at: at,
    };
  }

  private itemParts(draft: ItemDraft, at: Instant): void {
    this.checkCategories(draft.catalogCategoryIds);
    for (const category_id of new Set(draft.catalogCategoryIds))
      this.sql.insert('item_category', { item_id: draft.id, category_id }, 'OR IGNORE');
    for (const file of draft.attachments) {
      this.insertAttachment(file, at);
      this.join({ kind: 'ITEM', id: draft.id }, file.id, at);
    }
  }

  // Expenses -----------------------------------------------------------------------------------------------------------

  protected insertPlatform(platform: { readonly id: string; readonly name: string }, at: Instant): string {
    const name = this.requireName(platform.name, 'Enter a merchant name');
    this.sql.insert('platform', {
      id: platform.id,
      name,
      website: null,
      logo_attachment_id: null,
      description: null,
      created_at: at,
      updated_at: at,
      archived_at: null,
    });
    this.audit(M.ENTITY.platform, platform.id, 'CREATED', { next: { name } });
    return platform.id;
  }

  /** Edits the description of an expense. A single category also takes the purchase's whole amount; several need a split. */
  editExpense(edit: ExpenseEdit): void {
    this.write(() => {
      const existing = this.find<M.ExpenseRow>('expense', edit.expenseId) ?? this.fail('That expense no longer exists');
      const title = this.requireName(edit.title, 'Enter a title');
      const at = this.clock();
      const platformId = edit.newPlatform ? this.insertPlatform(edit.newPlatform, at) : edit.platformId;
      this.checkCategories(edit.categoryIds);
      const c = edit.classification;
      this.sql.update('expense', edit.expenseId, {
        title,
        date: edit.date,
        platform_id: platformId,
        frequency: c?.frequency ?? null,
        predictability: c?.predictability ?? null,
        necessity: c?.necessity ?? null,
        description: clean(edit.description),
        status: edit.status,
        is_subscription: flag(edit.isSubscription),
        updated_at: at,
      });
      const before = this.sql
        .all<{ category_id: string }>('SELECT category_id FROM expense_category WHERE expense_id = ?', edit.expenseId)
        .map((row) => row.category_id);
      const after = [...new Set(edit.categoryIds)];
      if (before.length !== after.length || after.some((id) => !before.includes(id))) {
        this.sql.run('DELETE FROM expense_category WHERE expense_id = ?', edit.expenseId);
        for (const category_id of after) this.sql.insert('expense_category', { expense_id: edit.expenseId, category_id });
        const purchases = this.sql.all<M.TxRow>(
          "SELECT * FROM financial_transaction WHERE expense_id = ? AND type = 'PURCHASE'",
          edit.expenseId,
        );
        for (const purchase of purchases) {
          this.sql.run('DELETE FROM transaction_category WHERE transaction_id = ?', purchase.id);
          for (const category_id of after) this.sql.insert('transaction_category', { transaction_id: purchase.id, category_id });
          const [only] = after;
          if (only === undefined) this.setAllocations(purchase.id, purchase.currency, [], at);
          else if (after.length === 1) this.setAllocations(purchase.id, purchase.currency, [[only, purchase.amount_minor]], at);
          this.reallocateDependents(purchase.id, at);
        }
      }
      this.audit(M.ENTITY.expense, edit.expenseId, 'UPDATED', {
        previous: {
          title: existing.title,
          platformId: existing.platform_id,
          necessity: existing.necessity,
          categories: before.join(','),
        },
        next: { title, platformId, necessity: c?.necessity ?? null, categories: after.join(',') },
      });
    });
  }

  /** The expense a schedule repeats. It has no payment until one posts. */
  createTemplate(draft: TemplateDraft, date: LocalDate): string {
    return this.write(() => {
      const title = this.requireName(draft.title, 'Enter a title');
      this.checkCategories(draft.categoryIds);
      const at = this.clock();
      const c = draft.classification;
      this.sql.insert('expense', {
        id: draft.id,
        title,
        date,
        platform_id: draft.platformId,
        frequency: c?.frequency ?? null,
        predictability: c?.predictability ?? null,
        necessity: c?.necessity ?? null,
        description: null,
        status: 'PLANNED',
        is_subscription: flag(draft.isSubscription),
        created_at: at,
        updated_at: at,
        archived_at: null,
      });
      for (const category_id of draft.categoryIds) this.sql.insert('expense_category', { expense_id: draft.id, category_id });
      this.audit(M.ENTITY.expense, draft.id, 'CREATED', { next: { title }, note: 'Recurring template' });
      return draft.id;
    });
  }

  // Budgets, schedules and settings ------------------------------------------------------------------------------------

  saveBudget(draft: BudgetDraft): string {
    return this.write(() => {
      const name = this.requireName(draft.name);
      if (!(draft.amount >= 0 && draft.amount <= MAX_SAFE_MINOR)) this.fail('Enter a valid limit');
      this.checkCurrency(draft.currency);
      if (!isZone(draft.timeZone)) this.fail('Choose a valid time zone');
      if (draft.endDate !== null && draft.endDate < draft.startDate) this.fail('The end date must be on or after the start date');
      if (draft.period === 'CUSTOM' && draft.endDate === null) this.fail('A custom period needs an end date');
      if (draft.categoryId !== null) this.checkCategories([draft.categoryId]);
      const at = this.clock();
      const row = {
        name,
        amount_minor: draft.amount,
        currency: draft.currency,
        category_id: draft.categoryId,
        time_zone: draft.timeZone,
        period: draft.period,
        start_date: draft.startDate,
        end_date: draft.endDate,
        is_active: draft.isActive ? 1 : 0,
        updated_at: at,
      };
      const existing = this.find<M.BudgetRow>('budget', draft.id);
      if (existing) this.sql.update('budget', draft.id, row);
      else this.sql.insert('budget', { id: draft.id, ...row, created_at: at, archived_at: null });
      this.audit(
        M.ENTITY.budget,
        draft.id,
        existing ? 'UPDATED' : 'CREATED',
        existing
          ? {
              previous: { amountMinor: existing.amount_minor, period: existing.period },
              next: { amountMinor: draft.amount, period: draft.period },
            }
          : { next: { name, amountMinor: draft.amount } },
      );
      if (draft.isActive) {
        // Spending in other currencies now needs a value in this one.
        this.sql.run(
          `INSERT OR IGNORE INTO budget_valuation(transaction_id, budget_currency, status, equivalent_minor)
           SELECT t.id, ?, 'PENDING', NULL FROM financial_transaction t WHERE t.type IN (${SPENDING_TYPES}) AND t.currency <> ?
           AND NOT EXISTS (SELECT 1 FROM account_entry e WHERE e.transaction_id = t.id AND e.currency = ?)`,
          draft.currency,
          draft.currency,
          draft.currency,
        );
      }
      return draft.id;
    });
  }

  saveRecurring(draft: RecurringDraft): string {
    return this.write(() => {
      this.checkAmount(draft.amount);
      this.checkCurrency(draft.currency);
      if (!this.find('expense', draft.expenseId)) this.fail('Choose the expense this schedule repeats');
      if (draft.frequency === 'CUSTOM' && !((draft.customDays ?? 0) > 0)) this.fail('Enter the interval in days');
      if (draft.endDate !== null && draft.endDate < draft.startDate) this.fail('The end date must be on or after the start date');
      if (draft.reminderDays !== null && draft.reminderDays < 0) this.fail('Reminder days cannot be negative');
      if (draft.sourceId !== null && !this.find('payment_source', draft.sourceId)) this.fail('Choose an account');
      const at = this.clock();
      const row = {
        expense_id: draft.expenseId,
        expected_amount_minor: draft.amount,
        currency: draft.currency,
        frequency: draft.frequency,
        custom_interval_days: draft.frequency === 'CUSTOM' ? draft.customDays : null,
        start_date: draft.startDate,
        end_date: draft.endDate,
        next_due_date: draft.nextDueDate,
        payment_source_id: draft.sourceId,
        auto_renewal: flag(draft.autoRenewal),
        status: draft.status,
        reminder_days_before: draft.reminderDays,
        updated_at: at,
      };
      const existing = this.find<M.RecurringRow>('recurring_expense', draft.id);
      if (existing) this.sql.update('recurring_expense', draft.id, row);
      else this.sql.insert('recurring_expense', { id: draft.id, ...row, created_at: at });
      this.audit(
        M.ENTITY.recurring,
        draft.id,
        existing ? 'UPDATED' : 'CREATED',
        existing
          ? {
              previous: {
                amountMinor: existing.expected_amount_minor,
                nextDueDate: existing.next_due_date,
                status: existing.status,
              },
              next: { amountMinor: draft.amount, nextDueDate: draft.nextDueDate, status: draft.status },
            }
          : { next: { expenseId: draft.expenseId, amountMinor: draft.amount, frequency: draft.frequency } },
      );
      return draft.id;
    });
  }

  setRecurringStatus(id: string, status: M.RecurringStatus): void {
    this.write(() => {
      const existing = this.find<M.RecurringRow>('recurring_expense', id) ?? this.fail('That schedule no longer exists');
      this.sql.update('recurring_expense', id, { status, updated_at: this.clock() });
      this.audit(M.ENTITY.recurring, id, 'UPDATED', { previous: { status: existing.status }, next: { status } });
    });
  }

  /** Moves a schedule to its next due date after a payment. It completes once the end date has passed. */
  advanceRecurring(id: string): void {
    this.write(() => {
      const row = this.find<M.RecurringRow>('recurring_expense', id) ?? this.fail('That schedule no longer exists');
      const next = nextDue(row.next_due_date, row.frequency, row.custom_interval_days);
      const status = row.frequency === 'ONE_TIME' || (row.end_date !== null && next > row.end_date) ? 'COMPLETED' : row.status;
      this.sql.update('recurring_expense', id, { next_due_date: next, status, updated_at: this.clock() });
      this.audit(M.ENTITY.recurring, id, 'UPDATED', {
        previous: { nextDueDate: row.next_due_date },
        next: { nextDueDate: next, status },
        note: 'Payment recorded',
      });
    });
  }

  saveSetting(key: (typeof SETTING)[keyof typeof SETTING], value: string): void {
    this.write(() => {
      if (key === SETTING.currency && !isCurrencyCode(value)) this.fail('Use a three-letter currency code');
      if (key === SETTING.zone && !isZone(value)) this.fail('Choose a valid time zone');
      this.sql.insert('app_setting', { key, value, updated_at: this.clock() }, 'OR REPLACE');
    });
  }

  // Attachments --------------------------------------------------------------------------------------------------------

  protected insertAttachment(file: NewAttachment, at: Instant): void {
    if (this.find('attachment', file.id)) return;
    this.sql.insert('attachment', {
      id: file.id,
      file_name: file.fileName,
      local_path: file.localPath,
      mime_type: file.mimeType,
      type: file.type,
      size_bytes: file.sizeBytes,
      checksum: file.checksum,
      thumbnail_path: null,
      description: null,
      tag: file.tag,
      created_at: at,
      updated_at: at,
    });
    this.audit(M.ENTITY.attachment, file.id, 'CREATED', { next: { fileName: file.fileName, mimeType: file.mimeType } });
  }

  protected join(owner: AttachmentOwner, attachmentId: string, at: Instant): void {
    const { table, column } = OWNER[owner.kind];
    this.sql.insert(
      table,
      { id: newId(), [column]: owner.id, attachment_id: attachmentId, created_at: at, updated_at: at },
      'OR IGNORE',
    );
  }

  attach(owner: AttachmentOwner, file: NewAttachment): void {
    this.write(() => {
      const at = this.clock();
      this.insertAttachment(file, at);
      this.join(owner, file.id, at);
      this.audit(OWNER[owner.kind].entity, owner.id, 'UPDATED', { next: { attachmentAdded: file.fileName } });
    });
  }

  /** Says what a document is. */
  tagAttachment(id: string, tag: M.DocumentTag | null): void {
    this.write(() => {
      const existing = this.find<M.AttachmentRow>('attachment', id) ?? this.fail('That file no longer exists');
      if (existing.tag === tag) return;
      this.sql.update('attachment', id, { tag, updated_at: this.clock() });
      this.audit(M.ENTITY.attachment, id, 'UPDATED', { previous: { tag: existing.tag }, next: { tag } });
    });
  }

  detach(owner: AttachmentOwner, attachmentId: string): void {
    this.write(() => {
      if (owner.kind !== 'EXPENSE' && owner.kind !== 'ITEM') this.fail('Removing this attachment is not supported');
      const { table, column, entity } = OWNER[owner.kind];
      this.sql.run(`DELETE FROM ${table} WHERE ${column} = ? AND attachment_id = ?`, owner.id, attachmentId);
      this.audit(entity, owner.id, 'UPDATED', { previous: { attachmentRemoved: attachmentId } });
    });
  }
}
