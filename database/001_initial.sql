-- Mobile expense database, initial migration. Apply once to a new database.

PRAGMA foreign_keys = ON;

BEGIN IMMEDIATE;

CREATE TABLE attachment (
    id TEXT PRIMARY KEY NOT NULL,
    file_name TEXT NOT NULL,
    local_path TEXT NOT NULL,
    mime_type TEXT NOT NULL,
    type TEXT NOT NULL CHECK (type IN ('IMAGE', 'PDF', 'DOCUMENT', 'SPREADSHEET', 'OTHER')),
    size_bytes INTEGER NOT NULL CHECK (size_bytes IS NULL OR (typeof(size_bytes) = 'integer' AND size_bytes BETWEEN 0 AND 9007199254740991)),
    checksum TEXT,
    thumbnail_path TEXT,
    description TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE payment_source (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    type TEXT NOT NULL CHECK (type IN ('BANK_ACCOUNT', 'CREDIT_CARD', 'CASH', 'DIGITAL_WALLET', 'INVESTMENT_ACCOUNT', 'PPF', 'OTHER')),
    balance_kind TEXT NOT NULL CHECK (balance_kind IN ('ASSET', 'LIABILITY')),
    institution_name TEXT,
    masked_number TEXT,
    currency TEXT NOT NULL CHECK (currency GLOB '[A-Z][A-Z][A-Z]'),
    opening_balance_minor INTEGER NOT NULL CHECK (opening_balance_minor IS NULL OR (typeof(opening_balance_minor) = 'integer' AND opening_balance_minor BETWEEN -9007199254740991 AND 9007199254740991)),
    credit_limit_minor INTEGER CHECK (credit_limit_minor IS NULL OR (typeof(credit_limit_minor) = 'integer' AND credit_limit_minor BETWEEN 0 AND 9007199254740991)),
    bill_date INTEGER CHECK (bill_date IS NULL OR (typeof(bill_date) = 'integer' AND bill_date BETWEEN 1 AND 31)),
    bill_payment_due_date INTEGER CHECK (bill_payment_due_date IS NULL OR (typeof(bill_payment_due_date) = 'integer' AND bill_payment_due_date BETWEEN 1 AND 31)),
    description TEXT,
    status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE', 'CLOSED')),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    archived_at TEXT,
    UNIQUE (id, currency)
);

CREATE TABLE payment_method (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    type TEXT NOT NULL CHECK (type IN ('DEBIT_CARD', 'UPI', 'BANK_TRANSFER', 'DIRECT_DEBIT', 'OTHER', 'UNKNOWN')),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    archived_at TEXT
);

CREATE TABLE category (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    parent_id TEXT REFERENCES category(id),
    type TEXT NOT NULL CHECK (type IN ('EXPENSE', 'INCOME', 'TRANSFER', 'INVESTMENT', 'TAX', 'OTHER')),
    icon TEXT,
    color TEXT,
    description TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    archived_at TEXT,
    CHECK (parent_id <> id)
);

CREATE TABLE platform (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    website TEXT,
    logo_attachment_id TEXT REFERENCES attachment(id),
    description TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    archived_at TEXT
);

CREATE TABLE item (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    company TEXT,
    category TEXT NOT NULL CHECK (category IN ('DIGITAL', 'PHYSICAL', 'SERVICE', 'FINANCIAL', 'OTHER')),
    quantity REAL NOT NULL CHECK (typeof(quantity) IN ('real','integer') AND quantity > 0 OR quantity IS NULL),
    weight REAL CHECK (typeof(weight) IN ('real','integer') AND weight > 0 OR weight IS NULL),
    weight_unit TEXT CHECK (weight_unit IN ('GRAM', 'KILOGRAM', 'MILLIMETER', 'CENTIMETER', 'METER', 'LITER', 'MILLILITER', 'PIECE', 'OTHER')),
    size REAL CHECK (typeof(size) IN ('real','integer') AND size > 0 OR size IS NULL),
    size_unit TEXT CHECK (size_unit IN ('GRAM', 'KILOGRAM', 'MILLIMETER', 'CENTIMETER', 'METER', 'LITER', 'MILLILITER', 'PIECE', 'OTHER')),
    is_virtual INTEGER NOT NULL CHECK (is_virtual IS NULL OR (typeof(is_virtual) = 'integer' AND is_virtual BETWEEN 0 AND 1)),
    frequency TEXT NOT NULL CHECK (frequency IN ('ONE_TIME', 'DAILY', 'WEEKLY', 'MONTHLY', 'QUARTERLY', 'HALF_YEARLY', 'YEARLY', 'CUSTOM')),
    predictability TEXT NOT NULL CHECK (predictability IN ('PLANNED', 'UNPLANNED', 'EMERGENCY')),
    necessity TEXT NOT NULL CHECK (necessity IN ('ESSENTIAL', 'IMPORTANT', 'OPTIONAL', 'AVOIDABLE')),
    description TEXT,
    valid_until TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    archived_at TEXT
);

CREATE TABLE expense (
    id TEXT PRIMARY KEY NOT NULL,
    title TEXT NOT NULL,
    date TEXT NOT NULL,
    platform_id TEXT REFERENCES platform(id),
    frequency TEXT CHECK (frequency IN ('ONE_TIME', 'DAILY', 'WEEKLY', 'MONTHLY', 'QUARTERLY', 'HALF_YEARLY', 'YEARLY', 'CUSTOM')),
    predictability TEXT CHECK (predictability IN ('PLANNED', 'UNPLANNED', 'EMERGENCY')),
    necessity TEXT CHECK (necessity IN ('ESSENTIAL', 'IMPORTANT', 'OPTIONAL', 'AVOIDABLE')),
    description TEXT,
    status TEXT NOT NULL CHECK (status IN ('PLANNED', 'ACTIVE', 'COMPLETED', 'CANCELLED')),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    archived_at TEXT,
    CHECK ((frequency IS NULL) = (necessity IS NULL) AND (necessity IS NULL) = (predictability IS NULL))
);

CREATE TABLE expense_item (
    expense_id TEXT NOT NULL REFERENCES expense(id),
    item_id TEXT NOT NULL REFERENCES item(id),
    quantity REAL NOT NULL CHECK (typeof(quantity) IN ('real','integer') AND quantity > 0 OR quantity IS NULL),
    unit_price_minor INTEGER CHECK (unit_price_minor IS NULL OR (typeof(unit_price_minor) = 'integer' AND unit_price_minor BETWEEN 0 AND 9007199254740991)),
    currency TEXT CHECK (currency GLOB '[A-Z][A-Z][A-Z]'),
    discount_minor INTEGER CHECK (discount_minor IS NULL OR (typeof(discount_minor) = 'integer' AND discount_minor BETWEEN 0 AND 9007199254740991)),
    notes TEXT,
    PRIMARY KEY (expense_id, item_id),
    CHECK ((unit_price_minor IS NULL AND discount_minor IS NULL) OR currency IS NOT NULL)
);

CREATE TABLE expense_category (
    expense_id TEXT NOT NULL REFERENCES expense(id),
    category_id TEXT NOT NULL REFERENCES category(id),
    PRIMARY KEY (expense_id, category_id)
);

CREATE TABLE financial_transaction (
    id TEXT PRIMARY KEY NOT NULL,
    external_transaction_id TEXT,
    type TEXT NOT NULL CHECK (type IN ('PURCHASE', 'CASHBACK', 'TAX', 'BANK_FEE', 'FOREX_FEE', 'REFUND', 'REVERSAL', 'TRANSFER', 'PAYMENT', 'INTEREST', 'ADJUSTMENT', 'INVESTMENT', 'WITHDRAWAL', 'DEPOSIT', 'OTHER')),
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'POSTED', 'FAILED', 'CANCELLED')),
    amount_minor INTEGER NOT NULL CHECK (amount_minor IS NULL OR (typeof(amount_minor) = 'integer' AND amount_minor BETWEEN 1 AND 9007199254740991)),
    currency TEXT NOT NULL CHECK (currency GLOB '[A-Z][A-Z][A-Z]'),
    transaction_date TEXT NOT NULL,
    posted_date TEXT,
    expense_id TEXT REFERENCES expense(id),
    description TEXT,
    notes TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    archived_at TEXT,
    CHECK ((status = 'POSTED') = (posted_date IS NOT NULL))
);

CREATE TABLE account_entry (
    id TEXT PRIMARY KEY NOT NULL,
    transaction_id TEXT NOT NULL REFERENCES financial_transaction(id),
    payment_source_id TEXT NOT NULL REFERENCES payment_source(id),
    direction TEXT NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount_minor INTEGER NOT NULL CHECK (amount_minor IS NULL OR (typeof(amount_minor) = 'integer' AND amount_minor BETWEEN 1 AND 9007199254740991)),
    currency TEXT NOT NULL CHECK (currency GLOB '[A-Z][A-Z][A-Z]'),
    payment_method_id TEXT REFERENCES payment_method(id),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (payment_source_id, currency) REFERENCES payment_source(id, currency)
);

CREATE TABLE transaction_relationship (
    id TEXT PRIMARY KEY NOT NULL,
    source_transaction_id TEXT NOT NULL REFERENCES financial_transaction(id),
    target_transaction_id TEXT NOT NULL REFERENCES financial_transaction(id),
    type TEXT NOT NULL CHECK (type IN ('RELATED_TO', 'TAX_ON', 'FEE_FOR', 'REFUND_OF', 'CASHBACK_FOR', 'REVERSAL_OF', 'INSTALLMENT_OF', 'SETTLEMENT_OF', 'ADJUSTMENT_OF')),
    description TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    CHECK (source_transaction_id <> target_transaction_id),
    UNIQUE (source_transaction_id, target_transaction_id, type)
);

CREATE TABLE account_conversion (
    transaction_id TEXT NOT NULL REFERENCES financial_transaction(id),
    original_amount_minor INTEGER NOT NULL CHECK (original_amount_minor IS NULL OR (typeof(original_amount_minor) = 'integer' AND original_amount_minor BETWEEN 1 AND 9007199254740991)),
    original_currency TEXT NOT NULL CHECK (original_currency GLOB '[A-Z][A-Z][A-Z]'),
    converted_amount_minor INTEGER NOT NULL CHECK (converted_amount_minor IS NULL OR (typeof(converted_amount_minor) = 'integer' AND converted_amount_minor BETWEEN 1 AND 9007199254740991)),
    converted_currency TEXT NOT NULL CHECK (converted_currency GLOB '[A-Z][A-Z][A-Z]'),
    exchange_rate TEXT NOT NULL,
    conversion_date TEXT,
    conversion_source TEXT,
    PRIMARY KEY (transaction_id)
);

CREATE TABLE budget_valuation (
    transaction_id TEXT NOT NULL REFERENCES financial_transaction(id),
    budget_currency TEXT NOT NULL CHECK (budget_currency GLOB '[A-Z][A-Z][A-Z]'),
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'SAVED')),
    equivalent_minor INTEGER CHECK (equivalent_minor IS NULL OR (typeof(equivalent_minor) = 'integer' AND equivalent_minor BETWEEN 0 AND 9007199254740991)),
    PRIMARY KEY (transaction_id, budget_currency),
    CHECK ((status = 'SAVED') = (equivalent_minor IS NOT NULL))
);

CREATE TABLE transaction_category (
    transaction_id TEXT NOT NULL REFERENCES financial_transaction(id),
    category_id TEXT NOT NULL REFERENCES category(id),
    PRIMARY KEY (transaction_id, category_id)
);

CREATE TABLE category_allocation (
    id TEXT PRIMARY KEY NOT NULL,
    transaction_id TEXT NOT NULL REFERENCES financial_transaction(id),
    category_id TEXT NOT NULL REFERENCES category(id),
    currency TEXT NOT NULL CHECK (currency GLOB '[A-Z][A-Z][A-Z]'),
    amount_minor INTEGER NOT NULL CHECK (amount_minor IS NULL OR (typeof(amount_minor) = 'integer' AND amount_minor BETWEEN 0 AND 9007199254740991)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (transaction_id, category_id, currency)
);

CREATE TABLE budget (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    amount_minor INTEGER NOT NULL CHECK (amount_minor IS NULL OR (typeof(amount_minor) = 'integer' AND amount_minor BETWEEN 0 AND 9007199254740991)),
    currency TEXT NOT NULL CHECK (currency GLOB '[A-Z][A-Z][A-Z]'),
    category_id TEXT REFERENCES category(id),
    time_zone TEXT NOT NULL,
    period TEXT NOT NULL CHECK (period IN ('WEEKLY', 'MONTHLY', 'QUARTERLY', 'YEARLY', 'CUSTOM')),
    start_date TEXT NOT NULL,
    end_date TEXT,
    is_active INTEGER NOT NULL CHECK (is_active IS NULL OR (typeof(is_active) = 'integer' AND is_active BETWEEN 0 AND 1)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    archived_at TEXT,
    CHECK (end_date >= start_date)
);

CREATE TABLE recurring_expense (
    id TEXT PRIMARY KEY NOT NULL,
    expense_id TEXT NOT NULL REFERENCES expense(id),
    expected_amount_minor INTEGER NOT NULL CHECK (expected_amount_minor IS NULL OR (typeof(expected_amount_minor) = 'integer' AND expected_amount_minor BETWEEN 1 AND 9007199254740991)),
    currency TEXT NOT NULL CHECK (currency GLOB '[A-Z][A-Z][A-Z]'),
    frequency TEXT NOT NULL CHECK (frequency IN ('ONE_TIME', 'DAILY', 'WEEKLY', 'MONTHLY', 'QUARTERLY', 'HALF_YEARLY', 'YEARLY', 'CUSTOM')),
    custom_interval_days INTEGER CHECK (custom_interval_days IS NULL OR (typeof(custom_interval_days) = 'integer' AND custom_interval_days BETWEEN 0 AND 9007199254740991)),
    start_date TEXT NOT NULL,
    end_date TEXT,
    next_due_date TEXT NOT NULL,
    payment_source_id TEXT REFERENCES payment_source(id),
    auto_renewal INTEGER CHECK (auto_renewal IS NULL OR (typeof(auto_renewal) = 'integer' AND auto_renewal BETWEEN 0 AND 1)),
    status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'PAUSED', 'COMPLETED', 'CANCELLED')),
    reminder_days_before INTEGER CHECK (reminder_days_before IS NULL OR (typeof(reminder_days_before) = 'integer' AND reminder_days_before BETWEEN 0 AND 9007199254740991)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    CHECK (end_date >= start_date),
    CHECK ((frequency = 'CUSTOM') = (custom_interval_days IS NOT NULL) AND (custom_interval_days IS NULL OR custom_interval_days > 0))
);

CREATE TABLE balance_snapshot (
    id TEXT PRIMARY KEY NOT NULL,
    payment_source_id TEXT NOT NULL REFERENCES payment_source(id),
    balance_minor INTEGER NOT NULL CHECK (balance_minor IS NULL OR (typeof(balance_minor) = 'integer' AND balance_minor BETWEEN -9007199254740991 AND 9007199254740991)),
    currency TEXT NOT NULL CHECK (currency GLOB '[A-Z][A-Z][A-Z]'),
    snapshot_date TEXT NOT NULL,
    description TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (payment_source_id, currency) REFERENCES payment_source(id, currency),
    UNIQUE (payment_source_id, snapshot_date)
);

CREATE TABLE item_attachment (
    id TEXT PRIMARY KEY NOT NULL,
    item_id TEXT NOT NULL REFERENCES item(id),
    attachment_id TEXT NOT NULL REFERENCES attachment(id),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (item_id, attachment_id)
);

CREATE TABLE expense_attachment (
    id TEXT PRIMARY KEY NOT NULL,
    expense_id TEXT NOT NULL REFERENCES expense(id),
    attachment_id TEXT NOT NULL REFERENCES attachment(id),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (expense_id, attachment_id)
);

CREATE TABLE payment_source_attachment (
    id TEXT PRIMARY KEY NOT NULL,
    payment_source_id TEXT NOT NULL REFERENCES payment_source(id),
    attachment_id TEXT NOT NULL REFERENCES attachment(id),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (payment_source_id, attachment_id)
);

CREATE TABLE financial_transaction_attachment (
    id TEXT PRIMARY KEY NOT NULL,
    financial_transaction_id TEXT NOT NULL REFERENCES financial_transaction(id),
    attachment_id TEXT NOT NULL REFERENCES attachment(id),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (financial_transaction_id, attachment_id)
);

CREATE TABLE audit_log (
    id TEXT PRIMARY KEY NOT NULL,
    entity_type TEXT NOT NULL,
    entity_id TEXT NOT NULL,
    action TEXT NOT NULL CHECK (action IN ('CREATED', 'UPDATED', 'ARCHIVED', 'RESTORED', 'RELATIONSHIP_CREATED', 'RELATIONSHIP_REMOVED')),
    previous_data TEXT,
    new_data TEXT,
    description TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE UNIQUE INDEX cashback_purchase_link ON transaction_relationship(source_transaction_id)
WHERE type = 'CASHBACK_FOR';

CREATE UNIQUE INDEX reversal_original_link ON transaction_relationship(source_transaction_id)
WHERE type = 'REVERSAL_OF';

CREATE TRIGGER validate_relationship_insert BEFORE INSERT ON transaction_relationship
BEGIN
    SELECT CASE
        WHEN NEW.type = 'CASHBACK_FOR' AND
            ((SELECT type FROM financial_transaction WHERE id = NEW.source_transaction_id) <> 'CASHBACK'
             OR (SELECT type FROM financial_transaction WHERE id = NEW.target_transaction_id) <> 'PURCHASE')
        THEN RAISE(ABORT, 'Cashback must link to a purchase')
        WHEN NEW.type = 'REVERSAL_OF' AND
            (SELECT type FROM financial_transaction WHERE id = NEW.source_transaction_id) <> 'REVERSAL'
        THEN RAISE(ABORT, 'Reversal link requires a reversal')
    END;
END;

CREATE TRIGGER validate_relationship_update BEFORE UPDATE ON transaction_relationship
BEGIN
    SELECT CASE
        WHEN NEW.type = 'CASHBACK_FOR' AND
            ((SELECT type FROM financial_transaction WHERE id = NEW.source_transaction_id) <> 'CASHBACK'
             OR (SELECT type FROM financial_transaction WHERE id = NEW.target_transaction_id) <> 'PURCHASE')
        THEN RAISE(ABORT, 'Cashback must link to a purchase')
        WHEN NEW.type = 'REVERSAL_OF' AND
            (SELECT type FROM financial_transaction WHERE id = NEW.source_transaction_id) <> 'REVERSAL'
        THEN RAISE(ABORT, 'Reversal link requires a reversal')
    END;
END;

CREATE INDEX entry_by_account ON account_entry(payment_source_id, transaction_id);

CREATE INDEX entry_by_transaction ON account_entry(transaction_id);

CREATE INDEX transactions_by_posting ON financial_transaction(status, posted_date);

CREATE INDEX transactions_by_expense ON financial_transaction(expense_id);

CREATE INDEX links_by_target ON transaction_relationship(target_transaction_id, type);

CREATE INDEX shares_by_category ON category_allocation(category_id, currency, transaction_id);

CREATE INDEX audit_by_entity ON audit_log(entity_type, entity_id, created_at);

CREATE VIEW account_balance AS
SELECT s.id AS payment_source_id, s.currency, s.opening_balance_minor + COALESCE(SUM(
    CASE WHEN t.status = 'POSTED' THEN e.amount_minor *
        CASE WHEN (s.balance_kind = 'ASSET' AND e.direction = 'CREDIT')
               OR (s.balance_kind = 'LIABILITY' AND e.direction = 'DEBIT') THEN 1 ELSE -1 END
    ELSE 0 END), 0) AS balance_minor
FROM payment_source s
LEFT JOIN account_entry e ON e.payment_source_id = s.id
LEFT JOIN financial_transaction t ON t.id = e.transaction_id
GROUP BY s.id;

PRAGMA user_version = 1;

COMMIT;
