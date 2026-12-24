-- Apply once after version 1. Keep existing accounts, events and balances.
PRAGMA foreign_keys = ON;
BEGIN IMMEDIATE;

CREATE TABLE item_category (
    item_id TEXT NOT NULL REFERENCES item(id),
    category_id TEXT NOT NULL REFERENCES category(id),
    PRIMARY KEY (item_id, category_id)
);
CREATE INDEX items_by_category ON item_category(category_id, item_id);

-- NULL preserves the unknown classification of older records.
ALTER TABLE expense ADD COLUMN is_subscription INTEGER
    CHECK (is_subscription IN (0, 1));

-- The existing masked_number column holds only the suffix on card records.
-- Retain the final four digits of legacy formatted numbers where available.
UPDATE payment_source
SET masked_number = CASE
    WHEN substr(trim(masked_number), -4) GLOB '[0-9][0-9][0-9][0-9]'
    THEN substr(trim(masked_number), -4)
    ELSE NULL END
WHERE type = 'CREDIT_CARD' AND masked_number IS NOT NULL;

CREATE TRIGGER card_suffix_insert BEFORE INSERT ON payment_source
WHEN NEW.type = 'CREDIT_CARD' AND NEW.masked_number NOT GLOB '[0-9][0-9][0-9][0-9]'
BEGIN
    SELECT RAISE(ABORT, 'Enter the final four card digits only');
END;

CREATE TRIGGER card_suffix_update BEFORE UPDATE OF type, masked_number ON payment_source
WHEN NEW.type = 'CREDIT_CARD' AND NEW.masked_number NOT GLOB '[0-9][0-9][0-9][0-9]'
BEGIN
    SELECT RAISE(ABORT, 'Enter the final four card digits only');
END;

PRAGMA user_version = 2;
COMMIT;
