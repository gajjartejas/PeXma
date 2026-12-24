# Personal Expense Management App
## TypeScript Data Models & Interfaces

**Technology:** React Native + TypeScript  
**Database target:** SQLite  
**Identifier:** UUID v4  
**Default currency:** INR  
**Architecture:** Entity-based, modular and extensible

---

# 1. Common Types

```typescript
/**
 * Unique identifier for every database entity.
 * Generate using UUID v4.
 */
export type UUID = string;

/**
 * ISO 8601 date-time string.
 *
 * Example:
 * 2026-11-04T12:30:00.000Z
 */
export type ISODateTime = string;

/**
 * ISO date string.
 *
 * Example:
 * 2026-11-04
 */
export type ISODate = string;

/**
 * ISO 4217 currency code.
 *
 * Examples:
 * INR, USD, EUR, GBP
 */
export type CurrencyCode = string;

/**
 * Monetary values must be stored as integer minor units.
 *
 * INR 100.50 = 10050 paise
 * USD 10.99 = 1099 cents
 *
 * Never use floating-point values for financial calculations.
 */
export type MoneyMinor = number;

/**
 * Standard metadata shared by database entities.
 */
export interface BaseEntity {
  /** Primary key: UUID v4. */
  id: UUID;

  /** Record creation timestamp. */
  createdAt: ISODateTime;

  /** Last modification timestamp. */
  updatedAt: ISODateTime;
}

/**
 * Soft deletion metadata.
 *
 * Financial records should generally be archived instead of
 * physically deleted to preserve transaction history.
 */
export interface ArchivableEntity {
  /** Whether the record has been archived. */
  isArchived: boolean;

  /** Timestamp when the record was archived. */
  archivedAt?: ISODateTime;
}
```

---

# 2. Expense Classification

```typescript
/**
 * Describes how frequently an item or expense occurs.
 */
export enum ExpenseFrequency {
  ONE_TIME = 'ONE_TIME',
  DAILY = 'DAILY',
  WEEKLY = 'WEEKLY',
  MONTHLY = 'MONTHLY',
  QUARTERLY = 'QUARTERLY',
  HALF_YEARLY = 'HALF_YEARLY',
  YEARLY = 'YEARLY',
  CUSTOM = 'CUSTOM',
}

/**
 * Describes whether an expense is planned or unexpected.
 */
export enum ExpensePredictability {
  PLANNED = 'PLANNED',
  UNPLANNED = 'UNPLANNED',
  EMERGENCY = 'EMERGENCY',
}

/**
 * Describes the importance of an expense.
 */
export enum ExpenseNecessity {
  /** Required for everyday life or essential obligations. */
  ESSENTIAL = 'ESSENTIAL',

  /** Valuable, but not strictly essential. */
  IMPORTANT = 'IMPORTANT',

  /** Discretionary spending. */
  OPTIONAL = 'OPTIONAL',

  /** Spending that could reasonably be avoided. */
  AVOIDABLE = 'AVOIDABLE',
}

/**
 * Classification assigned to an item or expense.
 */
export interface ItemExpenseClassification {
  frequency: ExpenseFrequency;

  predictability: ExpensePredictability;

  necessity: ExpenseNecessity;
}
```

---

# 3. Attachment Management

Attachments can belong to items, expenses, financial transactions, or payment sources.

The actual file must be stored in application-managed file storage. The database stores its metadata and relative file reference.

```typescript
/**
 * Supported attachment categories.
 */
export enum AttachmentType {
  IMAGE = 'IMAGE',
  PDF = 'PDF',
  DOCUMENT = 'DOCUMENT',
  SPREADSHEET = 'SPREADSHEET',
  OTHER = 'OTHER',
}

/**
 * Metadata for a file attached to an entity.
 */
export interface Attachment extends BaseEntity {
  /** Original filename selected by the user. */
  fileName: string;

  /** Relative application storage path. */
  localPath: string;

  /** MIME type, e.g. image/jpeg or application/pdf. */
  mimeType: string;

  /** Attachment classification. */
  type: AttachmentType;

  /** File size in bytes. */
  sizeBytes: number;

  /** Optional SHA-256 checksum for integrity verification. */
  checksum?: string;

  /** Optional thumbnail path for image previews. */
  thumbnailPath?: string;

  /** Optional description provided by the user. */
  description?: string;
}

/**
 * Attachment references.
 *
 * Attachments are stored in a separate table rather than
 * embedding complete file objects inside each entity.
 */
export interface AttachmentReference {
  attachmentId: UUID;
}
```

---

# 4. Payment Source Management

A payment source owns a balance. A payment method identifies how a payment was made against that balance.

## 4.1 Payment Source Enums

```typescript
export enum PaymentSourceType {
  BANK_ACCOUNT = 'BANK_ACCOUNT',

  CREDIT_CARD = 'CREDIT_CARD',

  CASH = 'CASH',

  DIGITAL_WALLET = 'DIGITAL_WALLET',

  INVESTMENT_ACCOUNT = 'INVESTMENT_ACCOUNT',

  PPF = 'PPF',

  OTHER = 'OTHER',
}

export interface PaymentMethod extends BaseEntity, ArchivableEntity {
  /** User-facing label, e.g. Google Pay UPI or debit card ending in 1234. */
  name: string;
  type: 'DEBIT_CARD' | 'UPI' | 'BANK_TRANSFER' | 'DIRECT_DEBIT' | 'OTHER' | 'UNKNOWN';
}

export enum PaymentSourceStatus {
  ACTIVE = 'ACTIVE',
  INACTIVE = 'INACTIVE',
  CLOSED = 'CLOSED',
}
```

## 4.2 Payment Source Interface

```typescript
export interface PaymentSource extends BaseEntity, ArchivableEntity {
  /** User-friendly name.
   * Example: HDFC Savings Account, ICICI Amazon Pay Card.
   */
  name: string;

  /** Financial instrument type. */
  type: PaymentSourceType;

  /** Assets track funds held. Liabilities track amounts owed, including credit card debt. */
  balanceKind: 'ASSET' | 'LIABILITY';

  /** Bank or financial institution name. */
  institutionName?: string;

  /**
   * Masked account/card number only.
   *
   * For credit cards, collect only the last four digits, e.g. 1234. Mask them for display.
   *
   * Never store CVV or complete card details.
   */
  maskedNumber?: string;

  /** Account's base currency. Default: INR. */
  currency: CurrencyCode;

  /**
   * Opening balance in minor units.
   *
   * This is the initial balance used for account reconciliation.
   */
  openingBalanceMinor: MoneyMinor;

  /** Optional credit card limit in minor units. */
  creditLimitMinor?: MoneyMinor;

  /** Credit card billing statement day (1-31). */
  billDate?: number;

  /** Credit card payment due day (1-31). */
  billPaymentDueDate?: number;

  /** Optional account/card description. */
  description?: string;

  /** Current operational status. */
  status: PaymentSourceStatus;

  /** Attachment references such as account documents. */
  attachments: AttachmentReference[];
}
```

**Note:** Current balance should be calculated from the opening balance and ledger entries, with optional balance snapshots for reconciliation. Do not rely on a manually editable balance as the financial source of truth.

---

# 5. Item Management

Items represent products, services, subscriptions, or financial products owned or purchased by the user.

## 5.1 Item Enums

```typescript
export enum ItemCategoryType {
  DIGITAL = 'DIGITAL',

  PHYSICAL = 'PHYSICAL',

  SERVICE = 'SERVICE',

  FINANCIAL = 'FINANCIAL',

  OTHER = 'OTHER',
}

export enum MeasurementUnit {
  GRAM = 'GRAM',
  KILOGRAM = 'KILOGRAM',

  MILLIMETER = 'MILLIMETER',
  CENTIMETER = 'CENTIMETER',
  METER = 'METER',

  LITER = 'LITER',
  MILLILITER = 'MILLILITER',

  PIECE = 'PIECE',

  OTHER = 'OTHER',
}
```

## 5.2 Item Interface

```typescript
export interface ExpenseItem extends BaseEntity, ArchivableEntity {
  /** Item name.
   * Example: Domain Registration, Coffee, Health Insurance.
   */
  name: string;

  /** Company or platform providing the item.
   * Example: Nescafe, Google, Namecheap, ICICI Lombard.
   */
  company?: string;

  /** Product type, e.g. PHYSICAL or SERVICE. */
  category: ItemCategoryType;

  /** Searchable catalog categories such as Electronics. */
  categoryIds: UUID[];

  /** Number of units purchased or owned. */
  quantity: number;

  /** Optional physical weight. */
  weight?: number;

  /** Unit associated with weight. */
  weightUnit?: MeasurementUnit;

  /** Optional physical dimension or size. */
  size?: number;

  /** Unit associated with size. */
  sizeUnit?: MeasurementUnit;

  /**
   * True for virtual/digital items.
   * False for physical items.
   */
  isVirtual: boolean;

  /** Expense classification. */
  classification: ItemExpenseClassification;

  /** Additional user notes. */
  description?: string;

  /** Invoice, images, insurance documents, etc. */
  attachments: AttachmentReference[];

  /** Optional item validity or expiration date. */
  validUntil?: ISODate;
}
```

Examples:

- Domain registration: DIGITAL.
- Pizza: PHYSICAL.
- Insurance: SERVICE.
- Amazon Pay balance: FINANCIAL.
- Bike servicing: SERVICE.

---

# 6. Expense Categories

Categories are reusable entities.

```typescript
export enum CategoryType {
  EXPENSE = 'EXPENSE',
  INCOME = 'INCOME',
  TRANSFER = 'TRANSFER',
  INVESTMENT = 'INVESTMENT',
  TAX = 'TAX',
  OTHER = 'OTHER',
}

export interface ExpenseCategory extends BaseEntity, ArchivableEntity {
  /** Category name. Example: Food, Transportation, Digital. */
  name: string;

  /** Optional parent category for nested categories. */
  parentCategoryId?: UUID;

  /** Classification of the category. */
  type: CategoryType;

  /** Optional icon identifier. */
  icon?: string;

  /** Optional display color. */
  color?: string;

  /** User-defined description. */
  description?: string;
}
```

Examples of nested categories:

```text
Food
  ├── Groceries
  ├── Restaurants
  └── Snacks

Digital
  ├── Domains
  ├── Hosting
  ├── Software
  └── OTT

Transportation
  ├── Fuel
  ├── Maintenance
  └── Insurance
```

---

# 7. Platform Management

A platform represents the merchant, seller, website, or service provider.

```typescript
export interface Platform extends BaseEntity, ArchivableEntity {
  /** Platform or merchant name. */
  name: string;

  /** Optional website address. */
  website?: string;

  /** Optional platform logo attachment. */
  logoAttachmentId?: UUID;

  /** Additional description. */
  description?: string;
}
```

Examples:

- Amazon
- Flipkart
- Swiggy
- Zomato
- Namecheap
- GoDaddy
- Google
- Apple

---

# 8. Expense Management

An expense represents the real-world purchase or financial obligation.

One expense can contain multiple items and multiple financial transactions.

## 8.1 Expense Status

```typescript
export enum ExpenseStatus {
  PLANNED = 'PLANNED',

  ACTIVE = 'ACTIVE',

  COMPLETED = 'COMPLETED',

  CANCELLED = 'CANCELLED',
}
```

## 8.2 Expense Interface

```typescript
export interface Expense extends BaseEntity, ArchivableEntity {
  /** Main expense title.
   * Example: Domain Registration, Monthly Groceries.
   */
  title: string;

  /** Date when the purchase or expense occurred. */
  date: ISODate;

  /** Associated platform or merchant. */
  platformId?: UUID;

  /** Associated item references. */
  itemIds: UUID[];

  /** Associated expense categories. */
  categoryIds: UUID[];

  /** Optional expense classification.
   * Allows classification at expense level when needed.
   */
  classification?: ItemExpenseClassification;

  /** Additional description. */
  description?: string;

  /** Explicit subscription flag. Omitted when unclassified. */
  isSubscription?: boolean;

  /** Expense status. */
  status: ExpenseStatus;

  /** Associated attachments. */
  attachments: AttachmentReference[];
}
```

---

# 9. Financial Transaction Management

A financial transaction represents an actual financial event.

It must remain independent of the expense entity.

## 9.1 Transaction Types

```typescript
export enum TransactionType {
  /** Original purchase debit. */
  PURCHASE = 'PURCHASE',

  /** Monetary reward credited for a merchant purchase. */
  CASHBACK = 'CASHBACK',

  /** Tax transaction, including applicable GST. */
  TAX = 'TAX',

  /** General bank charges. */
  BANK_FEE = 'BANK_FEE',

  /** Foreign exchange conversion fee. */
  FOREX_FEE = 'FOREX_FEE',

  /** Money received as a refund. */
  REFUND = 'REFUND',

  /** Bank reversal or cancellation of a posted transaction. */
  REVERSAL = 'REVERSAL',

  /** Transfer between two payment sources. */
  TRANSFER = 'TRANSFER',

  /** Payment against an existing liability. */
  PAYMENT = 'PAYMENT',

  /** Interest charged or received. */
  INTEREST = 'INTEREST',

  /** Financial correction or adjustment. */
  ADJUSTMENT = 'ADJUSTMENT',

  /** Investment contribution or purchase. */
  INVESTMENT = 'INVESTMENT',

  /** Withdrawal from an account. */
  WITHDRAWAL = 'WITHDRAWAL',

  /** Money received into an account. */
  DEPOSIT = 'DEPOSIT',

  /** Any other transaction. */
  OTHER = 'OTHER',
}
```

## 9.2 Transaction Status

```typescript
export enum TransactionStatus {
  /** Initiated but not yet confirmed by the financial institution. */
  PENDING = 'PENDING',

  /** Confirmed and posted to the account. */
  POSTED = 'POSTED',

  /** Transaction failed. */
  FAILED = 'FAILED',

  /** Transaction was cancelled before completion. */
  CANCELLED = 'CANCELLED',
}
```

## 9.3 Financial Transaction Interface

```typescript
/** Directions follow the customer statement: purchases debit, receipts credit. */
export interface AccountEntry extends BaseEntity {
  transactionId: UUID;
  paymentSourceId: UUID;
  direction: 'DEBIT' | 'CREDIT';
  amountMinor: MoneyMinor;
  currency: CurrencyCode;
  /** Required for bank-funded payments. Use UNKNOWN when the method is unavailable. */
  paymentMethodId?: UUID;
}

export interface FinancialTransaction
  extends BaseEntity, ArchivableEntity {

  /** Optional original transaction ID from bank statement. */
  externalTransactionId?: string;

  /** Transaction type. */
  transactionType: TransactionType;

  /** Current transaction status. */
  status: TransactionStatus;

  /**
   * Original transaction amount in minor units.
   *
   * Example:
   * USD 10.99 = 1099
   */
  amountMinor: MoneyMinor;

  /** Original transaction currency. */
  currency: CurrencyCode;

  /** Account impacts for this event. Each row belongs to this transaction. */
  entries: AccountEntry[];

  /** Optional evidence of a conversion actually applied by the institution. */
  accountConversion?: CurrencyConversion;

  /** Date when the financial event occurred. */
  transactionDate: ISODateTime;

  /** Date when the bank actually posted the transaction. */
  postedDate?: ISODateTime;

  /**
   * Associated expense.
   *
   * Optional because not all transactions are expenses.
   * Example: transfers and deposits.
   */
  expenseId?: UUID;

  /** Category labels for filtering. Monetary shares are defined in section 17. */
  categoryIds: UUID[];

  /** Description from bank or manually entered by user. */
  description?: string;

  /** Additional user notes. */
  notes?: string;

  /** Receipt, bank statement or other attachments. */
  attachments: AttachmentReference[];
}
```

## 9.4 Posting and balances

A posted event requires a posting date and its complete set of account entries. Each entry has a positive safe integer amount in the account’s currency. The original transaction amount describes the event and is never added to a balance a second time. Pending, failed and cancelled events contribute zero to posted balances and budgets. Archiving a posted event preserves its financial effect. Correct a posted movement with a linked entry that records the correction.

| Statement direction | Asset balance (funds held) | Liability balance (amount owed) |
| --- | --- | --- |
| Debit | Subtract | Add |
| Credit | Add | Subtract |

For example, ₹100 of interest earned credits savings by ₹100. A ₹100 interest charge debits a credit card and increases the amount owed by ₹100. A ₹700 debit card purchase and a ₹300 Google Pay UPI purchase funded by the same bank account debit that account by ₹1,000 in total. Their payment methods have no balances.

For a transfer between owned accounts, save two entries under one transaction, including the actual currency and amount for each distinct account. Debit the sending account and credit the receiving account. The original transaction amount and currency describe the sending side. Posting both entries is atomic. For example, debit 850000 paise from the INR account and credit 10000 cents to the USD account. Transfer principal contributes zero to spending. An independently charged fee has its own debit and a `FEE_FOR` link to the transfer. A credit card bill payment from a tracked bank account likewise debits the bank and credits the card liability once.

---

# 10. Transaction Relationships

This is the core feature for associating multiple financial transactions with a single real-world purchase.

## 10.1 Relationship Types

```typescript
export enum TransactionRelationshipType {
  /** General relationship between two transactions. */
  RELATED_TO = 'RELATED_TO',

  /** A tax transaction associated with another transaction. */
  TAX_ON = 'TAX_ON',

  /** A fee associated with another transaction. */
  FEE_FOR = 'FEE_FOR',

  /** A refund associated with its original transaction. */
  REFUND_OF = 'REFUND_OF',

  /** Links the cashback credit to the merchant purchase that earned it. */
  CASHBACK_FOR = 'CASHBACK_FOR',

  /** A reversal associated with the original transaction. */
  REVERSAL_OF = 'REVERSAL_OF',

  /** An installment associated with the original purchase. */
  INSTALLMENT_OF = 'INSTALLMENT_OF',

  /** A settlement associated with another transaction. */
  SETTLEMENT_OF = 'SETTLEMENT_OF',

  /** A correction associated with another transaction. */
  ADJUSTMENT_OF = 'ADJUSTMENT_OF',
}
```

## 10.2 Transaction Relationship Interface

```typescript
/**
 * Represents a directed relationship between two financial transactions.
 *
 * Example:
 *
 * Source transaction: GST ₹2.70
 * Target transaction: Forex fee ₹15.00
 * Relationship: TAX_ON
 *
 * This means GST was charged on the forex fee.
 */
export interface TransactionRelationship extends BaseEntity {

  /** Transaction that has the relationship. */
  sourceTransactionId: UUID;

  /** Transaction that the source transaction relates to. */
  targetTransactionId: UUID;

  /** Type of relationship. */
  relationshipType: TransactionRelationshipType;

  /** Optional explanation of the relationship. */
  description?: string;
}
```

## 10.3 Relationship Rules

- A transaction can have multiple related transactions.
- A transaction can participate in multiple relationships.
- Relationships are directed.
- Self-referencing relationships are not allowed.
- Circular relationships must be prevented where the relationship type requires an acyclic hierarchy.
- Duplicate relationships must be prevented.
- Unlinking must not delete either transaction.
- Relationship history should be preserved where required.

## 10.4 Cashback on a Merchant Purchase

Record each monetary cashback award as a separate `CASHBACK` transaction with its own amount, currency, status and dates. Use a positive amount in minor units. Record a CREDIT entry on the account that receives the reward. The receiving payment source can differ from the one used for the purchase.

Use `CASHBACK_FOR` with the cashback transaction as the source and the `PURCHASE` transaction as the target. A purchase can earn multiple credits. Each credit can link to at most one purchase. A user can link an existing credit after it posts. Removing or correcting the link changes which purchase receives the benefit in reports while preserving both account entries.

For example, a user pays a merchant ₹7,500 from a bank account and later receives ₹5 in a wallet.

| Transaction | Amount in minor units | Effect when posted |
| --- | ---: | --- |
| Merchant purchase | 750000 paise | Debit the bank account ₹7,500 |
| Linked cashback | 500 paise | Credit the wallet ₹5 |

The purchase details show ₹7,500 paid, ₹5 cashback and ₹7,495 net spent. While the cashback is pending, net spent remains ₹7,500 and the wallet balance stays unchanged. Only posted credits affect balances. The link attributes the credit to the purchase once when calculating net spend and creates no additional ledger entry. Compare amounts in a common currency using recorded conversion details.

For an instant Google Pay reward, both postings fall in the same budget period. If the ₹7,500 purchase posts in March and ₹5 arrives in April, March spending is ₹7,500 and April spending falls by ₹5. Linking the credit later preserves its receipt period.

A cashback clawback is a posted `REVERSAL` debit with one `REVERSAL_OF` link to the original cashback credit. The debit increases the purchase’s net cost and restores category spending in the month the money is taken back. A full reversal restores the exact shares credited, including rounding. For partial reversals, allocate against the remaining category credits and cap cumulative reversals at the original reward in its currency. If all of the ₹5 is taken back in May, May spending rises by ₹5 and lifetime net purchase cost returns to ₹7,500.

---

# 11. Currency Conversion

```typescript
/**
 * Represents the conversion details for an international transaction.
 *
 * Original amount and converted amount must both be preserved.
 */
export interface CurrencyConversion {
  /** Original amount in minor units. */
  originalAmountMinor: MoneyMinor;

  /** Original currency, e.g. USD. */
  originalCurrency: CurrencyCode;

  /** Actual converted amount in minor units. */
  convertedAmountMinor: MoneyMinor;

  /** Converted currency, e.g. INR. */
  convertedCurrency: CurrencyCode;

  /** Actual applied conversion rate. */
  exchangeRate: string; // Positive decimal, converted major units per original major unit.

  /** Date on which conversion was applied, if known. */
  conversionDate?: ISODateTime;

  /** Conversion source, e.g. bank or card network. */
  conversionSource?: string;
}
```

For a foreign purchase billed in the account currency, preserve the original purchase amount and the account entry’s actual billed amount. Use that billed amount directly when the budget currency matches. A conversion used solely for reporting belongs to the budget valuation below.

```typescript
export type BudgetValuation = {
  transactionId: UUID;
  budgetCurrency: CurrencyCode;
} & (
  | { status: 'PENDING' }
  | { status: 'SAVED'; equivalentMinor: MoneyMinor }
);
```

Keep at most one valuation per transaction and reporting currency. A posted US$10 purchase in a USD account immediately reduces its balance by 1000 cents. While its INR valuation is pending, mark every affected INR budget total incomplete and expose the known subtotal. When ₹850 is saved, include 85000 paise once in the purchase’s original posting period. Completing a valuation creates no account movement. Historical budgets use the saved equivalent until explicitly corrected and audited.

---

# 12. Recurring Expenses

Recurring expenses represent expected future expenses, not automatically confirmed transactions.

```typescript
export enum RecurringExpenseStatus {
  ACTIVE = 'ACTIVE',

  PAUSED = 'PAUSED',

  COMPLETED = 'COMPLETED',

  CANCELLED = 'CANCELLED',
}

export interface RecurringExpense extends BaseEntity {
  /** Expense template associated with recurrence. */
  expenseId: UUID;

  /** Expected payment amount. */
  expectedAmountMinor: MoneyMinor;

  /** Expected currency. */
  currency: CurrencyCode;

  /** Recurrence frequency. */
  frequency: ExpenseFrequency;

  /** Custom interval when frequency is CUSTOM. */
  customIntervalDays?: number;

  /** Recurrence start date. */
  startDate: ISODate;

  /** Optional recurrence end date. */
  endDate?: ISODate;

  /** Next expected payment date. */
  nextDueDate: ISODate;

  /** Expected payment source. */
  paymentSourceId?: UUID;

  /** Whether subscription auto-renewal is enabled. */
  autoRenewal?: boolean;

  /** Current recurrence status. */
  status: RecurringExpenseStatus;

  /** Additional reminder configuration. */
  reminderDaysBefore?: number;
}
```

---

# 13. Balance Snapshots

Maintain periodic balance snapshots to support reconciliation and historical financial reporting.

```typescript
export interface PaymentSourceBalanceSnapshot extends BaseEntity {
  /** Associated payment source. */
  paymentSourceId: UUID;

  /** Balance at the snapshot date in minor units. */
  balanceMinor: MoneyMinor;

  /** Currency of the snapshot. */
  currency: CurrencyCode;

  /** Date and time when the balance was recorded. */
  snapshotDate: ISODateTime;

  /** Optional explanation. */
  description?: string;
}
```

---

# 14. Budgets

```typescript
export enum BudgetPeriod {
  WEEKLY = 'WEEKLY',

  MONTHLY = 'MONTHLY',

  QUARTERLY = 'QUARTERLY',

  YEARLY = 'YEARLY',

  CUSTOM = 'CUSTOM',
}

export interface Budget extends BaseEntity, ArchivableEntity {
  /** Budget name. */
  name: string;

  /** Budget limit in minor units. */
  amountMinor: MoneyMinor;

  /** Budget currency. */
  currency: CurrencyCode;

  /** Optional category-specific budget. */
  categoryId?: UUID;

  /** IANA time zone used for period boundaries, e.g. Asia/Kolkata. */
  timeZone: string;

  /** Budget period. */
  period: BudgetPeriod;

  /** Budget start date. */
  startDate: ISODate;

  /** Optional budget end date. */
  endDate?: ISODate;

  /** Whether the budget is enabled. */
  isActive: boolean;
}
```

Use the posting date in the budget’s reporting time zone to assign each event to a period. Store the time zone on the budget. Purchases and separately posted charges increase spending. Linked cashback and purchase refunds reduce it on receipt. Cashback reversals increase it on posting. The overall budget counts each eligible transaction once. A category budget uses only its assigned shares. A period can have negative net spending when credits exceed charges.

---

# 15. Transaction Attachments

A transaction may have multiple attachments.

```typescript
export interface TransactionAttachment extends BaseEntity {
  /** Associated transaction. */
  transactionId: UUID;

  /** Associated attachment metadata. */
  attachmentId: UUID;
}
```

Equivalent association interfaces can be used for expenses, items and payment sources.

---

# 16. Expense Item Association

An expense may contain multiple items, and an item may be purchased in multiple expenses.

Use a separate association entity to preserve purchase-specific details.

```typescript
export interface ExpenseItemAssociation {
  /** Associated expense. */
  expenseId: UUID;

  /** Associated item. */
  itemId: UUID;

  /** Quantity purchased in this expense. */
  quantity: number;

  /** Unit price in minor units. */
  unitPriceMinor?: MoneyMinor;

  /** Currency of the item price. */
  currency?: CurrencyCode;

  /** Optional discount in minor units. */
  discountMinor?: MoneyMinor;

  /** Optional item-specific notes. */
  notes?: string;
}
```

---

# 17. Transaction Category Association

```typescript
/** A filter label carries no monetary effect. */
export interface TransactionCategoryAssociation {
  /** Financial transaction ID. */
  transactionId: UUID;

  /** Category ID. */
  categoryId: UUID;
}
```

## 17.1 Budget category allocations

```typescript
export interface TransactionCategoryAllocation extends BaseEntity {
  transactionId: UUID;
  categoryId: UUID;
  currency: CurrencyCode;
  amountMinor: MoneyMinor;
}
```

Use one row per transaction, category and currency. For a categorized purchase, primary allocation rows sum to the original purchase amount in its currency. A single category takes the whole amount. An uncategorized purchase still counts once toward overall spending. Expense and transaction labels alone do not allocate money. For a budget in another currency, distribute the saved equivalent using the same proportions.

Allocate a linked cashback credit using the purchase’s category proportions. Calculate shares in integer minor units, round down, then award remaining units in descending order of fractional remainder, breaking ties by category ID. Preserve the resulting shares for reversals. When a credit is relinked, update its allocations and any reversal allocations together, preserving each event’s posting period. Until linked, a posted reward reduces overall spending in its receipt period and carries no purchase category allocation.

| Event | Account movement | Groceries budget | Household budget |
| --- | --- | ---: | ---: |
| March purchase split 70/30 | ₹1,000 debit | +₹700 | +₹300 |
| April cashback | ₹5 credit | −₹3.50 | −₹1.50 |
| May full cashback reversal | ₹5 debit | +₹3.50 | +₹1.50 |

When a full reversal is valued in the same reporting currency as the reward, restore its saved budget shares and total. Keep any actual currency difference on the account entry distinct from that budget restoration.

---

# 18. Expense Category Association

```typescript
export interface ExpenseCategoryAssociation {
  /** Expense ID. */
  expenseId: UUID;

  /** Category ID. */
  categoryId: UUID;
}
```

---

# 19. Audit History

Financial data should retain a history of important modifications.

```typescript
export enum AuditAction {
  CREATED = 'CREATED',

  UPDATED = 'UPDATED',

  ARCHIVED = 'ARCHIVED',

  RESTORED = 'RESTORED',

  RELATIONSHIP_CREATED = 'RELATIONSHIP_CREATED',

  RELATIONSHIP_REMOVED = 'RELATIONSHIP_REMOVED',
}

export interface AuditLog extends BaseEntity {
  /** Entity type, e.g. Expense or FinancialTransaction. */
  entityType: string;

  /** ID of the affected entity. */
  entityId: UUID;

  /** Action performed. */
  action: AuditAction;

  /** Optional JSON representation of previous values. */
  previousData?: string;

  /** Optional JSON representation of new values. */
  newData?: string;

  /** Optional explanation. */
  description?: string;
}
```

---

# 20. Complete Entity Relationship Overview

```text
PaymentSource
    |
    |-- AccountEntry (optional PaymentMethod)
    |   \-- FinancialTransaction
    |       |
    |       |-- Expense
    |       |
    |       |-- BudgetValuation
    |       |-- TransactionCategoryAllocation
    |       |-- TransactionCategoryAssociation
    |       |
    |       |-- TransactionAttachment
    |       |
    |       |-- TransactionRelationship
    |               |
    |               |-- Source Transaction
    |               |-- Target Transaction
    |
    |-- PaymentSourceBalanceSnapshot
    |
    |-- AttachmentReference

Expense
    |
    |-- ExpenseItemAssociation
    |       |
    |       |-- Item
    |
    |-- ExpenseCategoryAssociation
    |
    |-- FinancialTransaction
    |
    |-- RecurringExpense
    |
    |-- AttachmentReference

Item
    |
    |-- ItemExpenseClassification
    |
    |-- AttachmentReference

ExpenseCategory
    |
    |-- Parent ExpenseCategory
```

---

# 21. Important Data Modeling Rules

1. All primary keys must use UUID v4.
2. All timestamps must use ISO 8601.
3. All financial amounts must use integer minor units.
4. Currency must always be stored with the monetary amount.
5. Never store CVV.
6. Never store complete card numbers or banking passwords.
7. An expense must not be treated as a financial transaction.
8. A transaction may belong to an expense.
9. An expense can have multiple financial transactions.
10. A financial transaction can participate in multiple relationships.
11. A transaction relationship must reference two valid transactions.
12. A transfer must not be counted as an expense.
13. A credit card bill payment must not be counted as a new expense.
14. Refunds must be independent transactions.
15. Reversals must be independent transactions.
16. Original transaction details must be preserved.
17. Pending transactions must be distinguishable from posted transactions.
18. Original currency and converted currency must be preserved.
19. Transaction date and posting date must be separate.
20. Attachments must be stored separately from the database records.
21. Item classification and expense classification should remain independently configurable.
22. Recurring expense definitions must be separate from actual posted transactions.
23. Balance snapshots must be independent of the transaction ledger.
24. Use foreign keys and database constraints to maintain referential integrity.

---

# 22. Suggested Module Structure

```text
src/
├── types/
│   ├── common.types.ts
│   ├── expense.types.ts
│   ├── item.types.ts
│   ├── payment-source.types.ts
│   ├── transaction.types.ts
│   ├── transaction-relationship.types.ts
│   ├── category.types.ts
│   ├── platform.types.ts
│   ├── attachment.types.ts
│   ├── recurring-expense.types.ts
│   ├── budget.types.ts
│   ├── currency.types.ts
│   ├── balance-snapshot.types.ts
│   └── audit.types.ts
│
├── enums/
│   ├── expense.enums.ts
│   ├── transaction.enums.ts
│   ├── payment-source.enums.ts
│   ├── category.enums.ts
│   └── common.enums.ts
│
└── database/
    ├── schema/
    └── migrations/
```

# 23. Mobile screens and acceptance criteria

[Revised mobile mockup](design/mobile-expenses.png)

- **Payment sources.** Card creation accepts the last four digits only and omits CVV throughout input, storage and logs. Collect the opening balance when creating a source. The account list and details use the derived posted balance. Label a credit card liability “Amount owed”. Keep statement day and payment due day separate.
- **Add expense.** Accept a positive amount and currency even for an expense with zero items. When itemized, show quantity, unit price, discounts and line totals. Show the sum and reconcile any difference with the amount paid before posting. Require a funding account for a posted payment and record the bank payment method where applicable. Save the expense, items, attachments’ metadata, allocations, purchase and entries in one transaction on confirmation. Cancelling or an interrupted write must leave no partial purchase.
- **My Expenses date range.** Show From and To calendar pickers above Net spending. Default to the current calendar month. Allow a single day and require From to be on or before To. Use the same active range in Filter Expenses. Refresh the spending summary and activity together after a valid selection. Include both selected dates in the reporting time zone, from local midnight on From up to the start of the day after To.
- **Activity and analytics.** Home, Expenses and Analytics use the same posted net-spending calculation, time zone, filters and reporting currency for their headers. Activity may also show wallet top-ups and card repayments with zero spending impact. A positive cashback receipt in Activity reduces spending. Show a signed category list or bar chart whenever any share is negative or the total is zero. Mark missing conversions as incomplete.
- **Filters.** Account matches the balance-owning source. Paid via matches the method on the same entry. Combine selections within a group with OR and across groups with AND. Return each matching event once. Use amount allocations for budget breakdowns and searchable item categories for catalog browsing.
- **Quick filters.** Needs includes ESSENTIAL and IMPORTANT expenses. Wants includes OPTIONAL and AVOIDABLE. Subscriptions uses the explicit expense subscription flag and can overlap either group. All includes unclassified expenses. A linked reward or reversal inherits the purchase classification for these filters and keeps its own posting period.
- **Expense details.** Show the amount paid, posted cashback received, amounts taken back, linked events and current net cost. Archive hides an expense from ordinary browsing while preserving posted report totals. Correct payment records an audited linked correction. Removing an item while composing a purchase edits the unsaved draft.
- **Acceptance example.** Save a ₹799 mouse and ₹599 keyboard on a credit card with zero opening balance. Link a ₹5 cashback credit posted to the card in the same month. After reopening the app, expect ₹1,398 paid, ₹5 cashback, ₹1,393 net spending and ₹1,393 owed. Archive the purchase and verify the balance and reporting totals remain the same.

**Scope.** This specification defines the mobile behavior and SQLite data contract. The mockup illustrates selected screens. Device rendering, accessibility and restart behavior require verification in the mobile implementation.
