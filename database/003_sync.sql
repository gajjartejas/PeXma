-- Apply once after version 2. Records every change so the phone app and the web app can sync.
-- Existing records and balances are untouched.
PRAGMA foreign_keys = ON;
BEGIN IMMEDIATE;

-- Settings that change reported totals, shared by every device. Theme and similar choices stay on the device.
CREATE TABLE app_setting (
    key TEXT PRIMARY KEY NOT NULL,
    value TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

-- Local bookkeeping. 'applying' is '1' while changes from another device are written, which silences the triggers.
CREATE TABLE sync_state (
    key TEXT PRIMARY KEY NOT NULL,
    value TEXT NOT NULL
);
INSERT INTO sync_state(key, value) VALUES ('applying', '0');

-- The latest change to each record. A record is a root row with its parts: an expense with its items, a transaction
-- with its entries. seq grows with every change, so "seq > last seen" lists what another device has not received.
-- origin is the device a received change came from, or NULL for a change made here.
CREATE TABLE sync_change (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    kind TEXT NOT NULL CHECK (kind IN ('attachment', 'payment_source', 'payment_method', 'category', 'platform', 'item', 'expense', 'transaction', 'relationship', 'budget', 'recurring', 'snapshot', 'audit', 'setting')),
    record_id TEXT NOT NULL,
    changed_at TEXT NOT NULL,
    deleted INTEGER NOT NULL CHECK (deleted IN (0, 1)),
    origin TEXT,
    UNIQUE (kind, record_id)
);

-- List existing records once, so the first sync sends everything.
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'attachment', id, updated_at, 0 FROM attachment;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'payment_source', id, updated_at, 0 FROM payment_source;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'payment_method', id, updated_at, 0 FROM payment_method;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'category', id, updated_at, 0 FROM category;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'platform', id, updated_at, 0 FROM platform;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'item', id, updated_at, 0 FROM item;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'expense', id, updated_at, 0 FROM expense;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'transaction', id, updated_at, 0 FROM financial_transaction;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'relationship', id, updated_at, 0 FROM transaction_relationship;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'budget', id, updated_at, 0 FROM budget;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'recurring', id, updated_at, 0 FROM recurring_expense;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'snapshot', id, updated_at, 0 FROM balance_snapshot;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'audit', id, created_at, 0 FROM audit_log;
INSERT INTO sync_change(kind, record_id, changed_at, deleted) SELECT 'setting', key, updated_at, 0 FROM app_setting;

-- Triggers delete then insert. An upsert needs SQLite 3.24, and an OR IGNORE on the outer statement would also apply to
-- a conflicting insert inside the trigger and lose the change.

-- Records
CREATE TRIGGER sync_attachment_insert AFTER INSERT ON attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'attachment' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('attachment', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_attachment_update AFTER UPDATE ON attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'attachment' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('attachment', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_attachment_delete AFTER DELETE ON attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'attachment' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('attachment', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_payment_source_insert AFTER INSERT ON payment_source
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'payment_source' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('payment_source', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_payment_source_update AFTER UPDATE ON payment_source
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'payment_source' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('payment_source', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_payment_source_delete AFTER DELETE ON payment_source
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'payment_source' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('payment_source', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_payment_method_insert AFTER INSERT ON payment_method
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'payment_method' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('payment_method', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_payment_method_update AFTER UPDATE ON payment_method
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'payment_method' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('payment_method', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_payment_method_delete AFTER DELETE ON payment_method
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'payment_method' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('payment_method', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_category_insert AFTER INSERT ON category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'category' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('category', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_category_update AFTER UPDATE ON category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'category' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('category', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_category_delete AFTER DELETE ON category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'category' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('category', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_platform_insert AFTER INSERT ON platform
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'platform' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('platform', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_platform_update AFTER UPDATE ON platform
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'platform' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('platform', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_platform_delete AFTER DELETE ON platform
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'platform' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('platform', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_item_insert AFTER INSERT ON item
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'item' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('item', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_item_update AFTER UPDATE ON item
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'item' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('item', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_item_delete AFTER DELETE ON item
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'item' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('item', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_expense_insert AFTER INSERT ON expense
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_expense_update AFTER UPDATE ON expense
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_expense_delete AFTER DELETE ON expense
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_financial_transaction_insert AFTER INSERT ON financial_transaction
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_financial_transaction_update AFTER UPDATE ON financial_transaction
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_financial_transaction_delete AFTER DELETE ON financial_transaction
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_transaction_relationship_insert AFTER INSERT ON transaction_relationship
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'relationship' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('relationship', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_transaction_relationship_update AFTER UPDATE ON transaction_relationship
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'relationship' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('relationship', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_transaction_relationship_delete AFTER DELETE ON transaction_relationship
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'relationship' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('relationship', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_budget_insert AFTER INSERT ON budget
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'budget' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('budget', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_budget_update AFTER UPDATE ON budget
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'budget' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('budget', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_budget_delete AFTER DELETE ON budget
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'budget' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('budget', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_recurring_expense_insert AFTER INSERT ON recurring_expense
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'recurring' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('recurring', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_recurring_expense_update AFTER UPDATE ON recurring_expense
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'recurring' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('recurring', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_recurring_expense_delete AFTER DELETE ON recurring_expense
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'recurring' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('recurring', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_balance_snapshot_insert AFTER INSERT ON balance_snapshot
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'snapshot' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('snapshot', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_balance_snapshot_update AFTER UPDATE ON balance_snapshot
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'snapshot' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('snapshot', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_balance_snapshot_delete AFTER DELETE ON balance_snapshot
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'snapshot' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('snapshot', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_audit_log_insert AFTER INSERT ON audit_log
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'audit' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('audit', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_audit_log_update AFTER UPDATE ON audit_log
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'audit' AND record_id = NEW.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('audit', NEW.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_audit_log_delete AFTER DELETE ON audit_log
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'audit' AND record_id = OLD.id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('audit', OLD.id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;
CREATE TRIGGER sync_app_setting_insert AFTER INSERT ON app_setting
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'setting' AND record_id = NEW.key;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('setting', NEW.key, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_app_setting_update AFTER UPDATE ON app_setting
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'setting' AND record_id = NEW.key;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('setting', NEW.key, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_app_setting_delete AFTER DELETE ON app_setting
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'setting' AND record_id = OLD.key;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('setting', OLD.key, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 1);
END;

-- Parts of a record: changing one marks the record it belongs to.
CREATE TRIGGER sync_payment_source_attachment_insert AFTER INSERT ON payment_source_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'payment_source' AND record_id = NEW.payment_source_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('payment_source', NEW.payment_source_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_payment_source_attachment_update AFTER UPDATE ON payment_source_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'payment_source' AND record_id = NEW.payment_source_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('payment_source', NEW.payment_source_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_payment_source_attachment_delete AFTER DELETE ON payment_source_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'payment_source' AND record_id = OLD.payment_source_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('payment_source', OLD.payment_source_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_item_category_insert AFTER INSERT ON item_category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'item' AND record_id = NEW.item_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('item', NEW.item_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_item_category_update AFTER UPDATE ON item_category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'item' AND record_id = NEW.item_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('item', NEW.item_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_item_category_delete AFTER DELETE ON item_category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'item' AND record_id = OLD.item_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('item', OLD.item_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_item_attachment_insert AFTER INSERT ON item_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'item' AND record_id = NEW.item_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('item', NEW.item_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_item_attachment_update AFTER UPDATE ON item_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'item' AND record_id = NEW.item_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('item', NEW.item_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_item_attachment_delete AFTER DELETE ON item_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'item' AND record_id = OLD.item_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('item', OLD.item_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_expense_item_insert AFTER INSERT ON expense_item
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = NEW.expense_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', NEW.expense_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_expense_item_update AFTER UPDATE ON expense_item
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = NEW.expense_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', NEW.expense_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_expense_item_delete AFTER DELETE ON expense_item
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = OLD.expense_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', OLD.expense_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_expense_category_insert AFTER INSERT ON expense_category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = NEW.expense_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', NEW.expense_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_expense_category_update AFTER UPDATE ON expense_category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = NEW.expense_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', NEW.expense_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_expense_category_delete AFTER DELETE ON expense_category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = OLD.expense_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', OLD.expense_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_expense_attachment_insert AFTER INSERT ON expense_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = NEW.expense_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', NEW.expense_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_expense_attachment_update AFTER UPDATE ON expense_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = NEW.expense_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', NEW.expense_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_expense_attachment_delete AFTER DELETE ON expense_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'expense' AND record_id = OLD.expense_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('expense', OLD.expense_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_account_entry_insert AFTER INSERT ON account_entry
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_account_entry_update AFTER UPDATE ON account_entry
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_account_entry_delete AFTER DELETE ON account_entry
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = OLD.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', OLD.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_account_conversion_insert AFTER INSERT ON account_conversion
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_account_conversion_update AFTER UPDATE ON account_conversion
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_account_conversion_delete AFTER DELETE ON account_conversion
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = OLD.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', OLD.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_budget_valuation_insert AFTER INSERT ON budget_valuation
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_budget_valuation_update AFTER UPDATE ON budget_valuation
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_budget_valuation_delete AFTER DELETE ON budget_valuation
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = OLD.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', OLD.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_transaction_category_insert AFTER INSERT ON transaction_category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_transaction_category_update AFTER UPDATE ON transaction_category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_transaction_category_delete AFTER DELETE ON transaction_category
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = OLD.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', OLD.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_category_allocation_insert AFTER INSERT ON category_allocation
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_category_allocation_update AFTER UPDATE ON category_allocation
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_category_allocation_delete AFTER DELETE ON category_allocation
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = OLD.transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', OLD.transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_financial_transaction_attachment_insert AFTER INSERT ON financial_transaction_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.financial_transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.financial_transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_financial_transaction_attachment_update AFTER UPDATE ON financial_transaction_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = NEW.financial_transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', NEW.financial_transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;
CREATE TRIGGER sync_financial_transaction_attachment_delete AFTER DELETE ON financial_transaction_attachment
WHEN (SELECT value FROM sync_state WHERE key = 'applying') = '0'
BEGIN
    DELETE FROM sync_change WHERE kind = 'transaction' AND record_id = OLD.financial_transaction_id;
    INSERT INTO sync_change(kind, record_id, changed_at, deleted)
    VALUES ('transaction', OLD.financial_transaction_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), 0);
END;

PRAGMA user_version = 3;
COMMIT;
