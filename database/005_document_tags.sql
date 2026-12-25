-- Apply once after version 4. Says what a document is, such as an invoice or a photo of the product.
-- The apps know the names that tag can hold. NULL means that nobody has said, and existing records keep that.
PRAGMA foreign_keys = ON;
BEGIN IMMEDIATE;

ALTER TABLE attachment ADD COLUMN tag TEXT;

-- Finds the payment that a line of a statement or an order belongs to.
CREATE INDEX entry_by_amount ON account_entry(payment_source_id, amount_minor);

PRAGMA user_version = 5;
COMMIT;
