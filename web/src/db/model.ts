/** Row shapes of database/*.sql, and the labels shown for each stored value. */

const labels = <const T extends Readonly<Record<string, string>>>(value: T): T => value;

export const FREQUENCY = labels({
  ONE_TIME: 'One time',
  DAILY: 'Daily',
  WEEKLY: 'Weekly',
  MONTHLY: 'Monthly',
  QUARTERLY: 'Quarterly',
  HALF_YEARLY: 'Half-yearly',
  YEARLY: 'Yearly',
  CUSTOM: 'Custom',
});
export const PREDICTABILITY = labels({ PLANNED: 'Planned', UNPLANNED: 'Unplanned', EMERGENCY: 'Emergency' });
export const NECESSITY = labels({ ESSENTIAL: 'Essential', IMPORTANT: 'Important', OPTIONAL: 'Optional', AVOIDABLE: 'Avoidable' });
export const ATTACHMENT_TYPE = labels({
  IMAGE: 'Image',
  PDF: 'PDF',
  DOCUMENT: 'Document',
  SPREADSHEET: 'Spreadsheet',
  OTHER: 'Other',
});
/** What a document is, as opposed to the type of its file. Matches DocumentTag in Enums.kt. */
export const DOCUMENT_TAG = labels({
  PRODUCT: 'Product photo',
  BILL: 'Bill or receipt',
  INVOICE: 'Invoice',
  PRODUCT_PAGE: 'Product page',
  ORDER: 'Order confirmation',
  PAYMENT: 'Payment proof',
  WARRANTY: 'Warranty',
  MANUAL: 'Manual',
  RETURN: 'Return or refund',
  STATEMENT: 'Statement',
  OTHER: 'Other document',
});
export const SOURCE_TYPE = labels({
  CREDIT_CARD: 'Credit card',
  BANK_ACCOUNT: 'Bank account',
  CASH: 'Cash',
  DIGITAL_WALLET: 'Digital wallet',
  INVESTMENT_ACCOUNT: 'Investment account',
  PPF: 'PPF',
  OTHER: 'Other',
});
export const SOURCE_TYPE_PLURAL = labels({
  CREDIT_CARD: 'Credit cards',
  BANK_ACCOUNT: 'Bank accounts',
  CASH: 'Cash',
  DIGITAL_WALLET: 'Wallets',
  INVESTMENT_ACCOUNT: 'Investments',
  PPF: 'PPF',
  OTHER: 'Other',
});
export const SOURCE_STATUS = labels({ ACTIVE: 'Active', INACTIVE: 'Inactive', CLOSED: 'Closed' });
export const METHOD_TYPE = labels({
  DEBIT_CARD: 'Debit card',
  UPI: 'UPI',
  BANK_TRANSFER: 'Bank transfer',
  DIRECT_DEBIT: 'Direct debit',
  OTHER: 'Other',
  UNKNOWN: 'Unknown',
});
export const ITEM_TYPE = labels({
  PHYSICAL: 'Physical',
  DIGITAL: 'Digital',
  SERVICE: 'Service',
  FINANCIAL: 'Financial',
  OTHER: 'Other',
});
export const UNIT = labels({
  GRAM: 'Gram',
  KILOGRAM: 'Kilogram',
  MILLIMETER: 'Millimeter',
  CENTIMETER: 'Centimeter',
  METER: 'Meter',
  LITER: 'Liter',
  MILLILITER: 'Milliliter',
  PIECE: 'Piece',
  OTHER: 'Other',
});
export const UNIT_SYMBOL = labels({
  GRAM: 'g',
  KILOGRAM: 'kg',
  MILLIMETER: 'mm',
  CENTIMETER: 'cm',
  METER: 'm',
  LITER: 'L',
  MILLILITER: 'mL',
  PIECE: 'pc',
  OTHER: '',
});
export const CATEGORY_TYPE = labels({
  EXPENSE: 'Expense',
  INCOME: 'Income',
  TRANSFER: 'Transfer',
  INVESTMENT: 'Investment',
  TAX: 'Tax',
  OTHER: 'Other',
});
export const EXPENSE_STATUS = labels({ PLANNED: 'Planned', ACTIVE: 'Active', COMPLETED: 'Completed', CANCELLED: 'Cancelled' });
export const TX_TYPE = labels({
  PURCHASE: 'Purchase',
  CASHBACK: 'Cashback',
  TAX: 'Tax',
  BANK_FEE: 'Bank fee',
  FOREX_FEE: 'Forex fee',
  REFUND: 'Refund',
  REVERSAL: 'Reversal',
  TRANSFER: 'Transfer',
  PAYMENT: 'Card payment',
  INTEREST: 'Interest',
  ADJUSTMENT: 'Correction',
  INVESTMENT: 'Investment',
  WITHDRAWAL: 'Withdrawal',
  DEPOSIT: 'Deposit',
  OTHER: 'Other',
});
export const TX_STATUS = labels({ PENDING: 'Pending', POSTED: 'Posted', FAILED: 'Failed', CANCELLED: 'Cancelled' });
export const DIRECTION = labels({ DEBIT: 'Debit', CREDIT: 'Credit' });
export const LINK_TYPE = labels({
  RELATED_TO: 'Related to',
  TAX_ON: 'Tax on',
  FEE_FOR: 'Fee for',
  REFUND_OF: 'Refund of',
  CASHBACK_FOR: 'Cashback for',
  REVERSAL_OF: 'Reversal of',
  INSTALLMENT_OF: 'Installment of',
  SETTLEMENT_OF: 'Settlement of',
  ADJUSTMENT_OF: 'Correction of',
});
export const RECURRING_STATUS = labels({ ACTIVE: 'Active', PAUSED: 'Paused', COMPLETED: 'Completed', CANCELLED: 'Cancelled' });
export const BUDGET_PERIOD = labels({
  WEEKLY: 'Weekly',
  MONTHLY: 'Monthly',
  QUARTERLY: 'Quarterly',
  YEARLY: 'Yearly',
  CUSTOM: 'Custom',
});
export const AUDIT_ACTION = labels({
  CREATED: 'Created',
  UPDATED: 'Updated',
  ARCHIVED: 'Archived',
  RESTORED: 'Restored',
  RELATIONSHIP_CREATED: 'Link added',
  RELATIONSHIP_REMOVED: 'Link removed',
});

export type Frequency = keyof typeof FREQUENCY;
export type Predictability = keyof typeof PREDICTABILITY;
export type Necessity = keyof typeof NECESSITY;
export type AttachmentType = keyof typeof ATTACHMENT_TYPE;
export type DocumentTag = keyof typeof DOCUMENT_TAG;
export type SourceType = keyof typeof SOURCE_TYPE;
export type SourceStatus = keyof typeof SOURCE_STATUS;
export type MethodType = keyof typeof METHOD_TYPE;
export type ItemType = keyof typeof ITEM_TYPE;
export type Unit = keyof typeof UNIT;
export type CategoryType = keyof typeof CATEGORY_TYPE;
export type ExpenseStatus = keyof typeof EXPENSE_STATUS;
export type TxType = keyof typeof TX_TYPE;
export type TxStatus = keyof typeof TX_STATUS;
export type Direction = keyof typeof DIRECTION;
export type LinkType = keyof typeof LINK_TYPE;
export type RecurringStatus = keyof typeof RECURRING_STATUS;
export type BudgetPeriod = keyof typeof BUDGET_PERIOD;
export type AuditAction = keyof typeof AUDIT_ACTION;

/** Names stored in audit_log.entity_type; the phone app writes the same ones. */
export const ENTITY = {
  expense: 'Expense',
  transaction: 'FinancialTransaction',
  source: 'PaymentSource',
  method: 'PaymentMethod',
  category: 'ExpenseCategory',
  platform: 'Platform',
  item: 'ExpenseItem',
  budget: 'Budget',
  recurring: 'RecurringExpense',
  snapshot: 'PaymentSourceBalanceSnapshot',
  attachment: 'Attachment',
} as const;

interface Timestamps {
  created_at: string;
  updated_at: string;
}
interface Archivable extends Timestamps {
  archived_at: string | null;
}

export interface ClassificationColumns<N extends null = never> {
  frequency: Frequency | N;
  predictability: Predictability | N;
  necessity: Necessity | N;
}

/** One of the apps' icons by name, or an emoji. A picture of the user's own comes before it. */
interface IconColumns {
  icon: string | null;
  icon_attachment_id: string | null;
}

export interface SourceRow extends Archivable, IconColumns {
  id: string;
  name: string;
  type: SourceType;
  balance_kind: 'ASSET' | 'LIABILITY';
  institution_name: string | null;
  masked_number: string | null;
  currency: string;
  opening_balance_minor: number;
  credit_limit_minor: number | null;
  bill_date: number | null;
  bill_payment_due_date: number | null;
  description: string | null;
  status: SourceStatus;
}
export interface MethodRow extends Archivable, IconColumns {
  id: string;
  name: string;
  type: MethodType;
}
export interface CategoryRow extends Archivable, IconColumns {
  id: string;
  name: string;
  parent_id: string | null;
  type: CategoryType;
  color: string | null;
  description: string | null;
}
export interface PlatformRow extends Archivable {
  id: string;
  name: string;
  website: string | null;
  icon: string | null;
  logo_attachment_id: string | null;
  description: string | null;
}
export interface ItemRow extends Archivable, ClassificationColumns {
  id: string;
  name: string;
  company: string | null;
  category: ItemType;
  quantity: number;
  weight: number | null;
  weight_unit: Unit | null;
  size: number | null;
  size_unit: Unit | null;
  is_virtual: number;
  description: string | null;
  valid_until: string | null;
  icon: string | null;
}
export interface ExpenseRow extends Archivable, ClassificationColumns<null> {
  id: string;
  title: string;
  date: string;
  platform_id: string | null;
  description: string | null;
  status: ExpenseStatus;
  is_subscription: number | null;
}
export interface ExpenseItemRow {
  expense_id: string;
  item_id: string;
  quantity: number;
  unit_price_minor: number | null;
  currency: string | null;
  discount_minor: number | null;
  notes: string | null;
}
export interface TxRow extends Archivable {
  id: string;
  external_transaction_id: string | null;
  type: TxType;
  status: TxStatus;
  amount_minor: number;
  currency: string;
  transaction_date: string;
  posted_date: string | null;
  expense_id: string | null;
  description: string | null;
  notes: string | null;
}
export interface EntryRow extends Timestamps {
  id: string;
  transaction_id: string;
  payment_source_id: string;
  direction: Direction;
  amount_minor: number;
  currency: string;
  payment_method_id: string | null;
}
export interface LinkRow extends Timestamps {
  id: string;
  source_transaction_id: string;
  target_transaction_id: string;
  type: LinkType;
  description: string | null;
}
export interface ConversionRow {
  transaction_id: string;
  original_amount_minor: number;
  original_currency: string;
  converted_amount_minor: number;
  converted_currency: string;
  exchange_rate: string;
  conversion_date: string | null;
  conversion_source: string | null;
}
export interface ValuationRow {
  transaction_id: string;
  budget_currency: string;
  status: 'PENDING' | 'SAVED';
  equivalent_minor: number | null;
}
export interface AllocationRow extends Timestamps {
  id: string;
  transaction_id: string;
  category_id: string;
  currency: string;
  amount_minor: number;
}
export interface BudgetRow extends Archivable {
  id: string;
  name: string;
  amount_minor: number;
  currency: string;
  category_id: string | null;
  time_zone: string;
  period: BudgetPeriod;
  start_date: string;
  end_date: string | null;
  is_active: number;
}
export interface RecurringRow extends Timestamps {
  id: string;
  expense_id: string;
  expected_amount_minor: number;
  currency: string;
  frequency: Frequency;
  custom_interval_days: number | null;
  start_date: string;
  end_date: string | null;
  next_due_date: string;
  payment_source_id: string | null;
  auto_renewal: number | null;
  status: RecurringStatus;
  reminder_days_before: number | null;
}
export interface SnapshotRow extends Timestamps {
  id: string;
  payment_source_id: string;
  balance_minor: number;
  currency: string;
  snapshot_date: string;
  description: string | null;
}
export interface AttachmentRow extends Timestamps {
  id: string;
  file_name: string;
  local_path: string;
  mime_type: string;
  type: AttachmentType;
  size_bytes: number;
  checksum: string | null;
  thumbnail_path: string | null;
  description: string | null;
  /** One of DOCUMENT_TAG, or a name that only a newer app knows. */
  tag: string | null;
}
export interface AuditRow extends Timestamps {
  id: string;
  entity_type: string;
  entity_id: string;
  action: AuditAction;
  previous_data: string | null;
  new_data: string | null;
  description: string | null;
}
export interface ChangeRow {
  seq: number;
  kind: string;
  record_id: string;
  changed_at: string;
  deleted: number;
  origin: string | null;
}

/** Records with their parts attached, as reports keep them in memory: only the columns that something shows. */
export type Entry = Pick<EntryRow, 'payment_source_id' | 'direction' | 'amount_minor' | 'currency' | 'payment_method_id'>;
export type Allocation = Pick<AllocationRow, 'category_id' | 'currency' | 'amount_minor'>;
export type Valuation = Omit<ValuationRow, 'transaction_id'>;
export type Link = Omit<LinkRow, keyof Timestamps>;
export type ExpenseLine = Omit<ExpenseItemRow, 'expense_id'>;
export interface Tx extends Omit<TxRow, 'updated_at'> {
  readonly entries: readonly Entry[];
  readonly labels: readonly string[];
  readonly allocations: readonly Allocation[];
  readonly valuations: readonly Valuation[];
  readonly conversion: ConversionRow | null;
  readonly attachmentIds: readonly string[];
}
export interface Expense extends Omit<ExpenseRow, keyof Timestamps> {
  readonly categoryIds: readonly string[];
  readonly lines: readonly ExpenseLine[];
  readonly attachmentIds: readonly string[];
}
export interface Item extends ItemRow {
  readonly categoryIds: readonly string[];
  readonly attachmentIds: readonly string[];
}
export interface Source extends SourceRow {
  readonly balance: number;
  readonly attachmentIds: readonly string[];
}

const TAG_WORDS: readonly (readonly [RegExp, DocumentTag])[] = (
  [
    ['invoice', 'INVOICE'],
    ['receipt|bill', 'BILL'],
    ['statement', 'STATEMENT'],
    ['warranty|guarantee', 'WARRANTY'],
    ['manual|guide', 'MANUAL'],
    ['return|refund', 'RETURN'],
    ['order', 'ORDER'],
    ['product', 'PRODUCT_PAGE'],
  ] as const
).map(([words, tag]) => [new RegExp(`(?<![a-z])(${words})s?(?![a-z])`), tag]);

/** What the file's name suggests. */
export const guessTag = (fileName: string): DocumentTag | null =>
  TAG_WORDS.find(([words]) => words.test(fileName.toLowerCase()))?.[1] ?? null;

export const isTag = (text: string | null): text is DocumentTag => text !== null && Object.hasOwn(DOCUMENT_TAG, text);
/** What a document is, or else the type of its file. */
export const documentLabel = (file: Pick<AttachmentRow, 'tag' | 'type'>): string =>
  isTag(file.tag) ? DOCUMENT_TAG[file.tag] : ATTACHMENT_TYPE[file.type];
