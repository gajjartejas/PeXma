-- Cuts a copy of a ledger down to one period, for reading elsewhere. Both apps run this on a copy, never on the ledger.
--
-- Before: turn foreign keys off, then CREATE TEMP TABLE period(start TEXT, finish TEXT) with one row: the first moment
-- of the period and the first moment after it, written as in the ledger. Run this in a transaction. After: VACUUM, so that
-- nothing of the deleted records stays behind in the file.

UPDATE sync_state SET value = '1' WHERE key = 'applying';

-- The transactions of the period, and the earlier purchases that its cashback, refunds and corrections refer to.
CREATE TEMP TABLE kept_transaction AS
WITH RECURSIVE kept(id) AS (
    SELECT id FROM financial_transaction, period
    WHERE coalesce(posted_date, transaction_date) >= start AND coalesce(posted_date, transaction_date) < finish
    UNION
    SELECT link.target_transaction_id FROM transaction_relationship link JOIN kept ON kept.id = link.source_transaction_id
    WHERE link.type IN ('CASHBACK_FOR', 'REFUND_OF', 'REVERSAL_OF', 'ADJUSTMENT_OF', 'FEE_FOR', 'TAX_ON')
)
SELECT id FROM kept;

CREATE UNIQUE INDEX temp.kept_transaction_id ON kept_transaction(id);

-- The opening balance becomes the one that leads, with the entries kept, to the balance when the period ends.
CREATE TEMP TABLE kept_balance AS
SELECT s.id, s.opening_balance_minor + coalesce(sum(
    ((t.posted_date < (SELECT finish FROM period)) - (k.id IS NOT NULL))
    * CASE WHEN (s.balance_kind = 'ASSET') = (e.direction = 'CREDIT') THEN e.amount_minor ELSE -e.amount_minor END), 0) AS opening
FROM payment_source s
LEFT JOIN account_entry e ON e.payment_source_id = s.id
LEFT JOIN financial_transaction t ON t.id = e.transaction_id AND t.status = 'POSTED'
LEFT JOIN kept_transaction k ON k.id = t.id
GROUP BY s.id;

UPDATE payment_source SET opening_balance_minor = (SELECT opening FROM kept_balance b WHERE b.id = payment_source.id);

DELETE FROM transaction_relationship
WHERE source_transaction_id NOT IN (SELECT id FROM kept_transaction) OR target_transaction_id NOT IN (SELECT id FROM kept_transaction);

DELETE FROM account_entry WHERE transaction_id NOT IN (SELECT id FROM kept_transaction);

DELETE FROM account_conversion WHERE transaction_id NOT IN (SELECT id FROM kept_transaction);

DELETE FROM budget_valuation WHERE transaction_id NOT IN (SELECT id FROM kept_transaction);

DELETE FROM transaction_category WHERE transaction_id NOT IN (SELECT id FROM kept_transaction);

DELETE FROM category_allocation WHERE transaction_id NOT IN (SELECT id FROM kept_transaction);

DELETE FROM financial_transaction_attachment WHERE financial_transaction_id NOT IN (SELECT id FROM kept_transaction);

DELETE FROM financial_transaction WHERE id NOT IN (SELECT id FROM kept_transaction);

DELETE FROM budget;

DELETE FROM recurring_expense;

DELETE FROM expense_item WHERE expense_id NOT IN (SELECT expense_id FROM financial_transaction WHERE expense_id IS NOT NULL);

DELETE FROM expense_category WHERE expense_id NOT IN (SELECT expense_id FROM financial_transaction WHERE expense_id IS NOT NULL);

DELETE FROM expense_attachment WHERE expense_id NOT IN (SELECT expense_id FROM financial_transaction WHERE expense_id IS NOT NULL);

DELETE FROM expense WHERE id NOT IN (SELECT expense_id FROM financial_transaction WHERE expense_id IS NOT NULL);

DELETE FROM item_category WHERE item_id NOT IN (SELECT item_id FROM expense_item);

DELETE FROM item_attachment WHERE item_id NOT IN (SELECT item_id FROM expense_item);

DELETE FROM item WHERE id NOT IN (SELECT item_id FROM expense_item);

DELETE FROM platform WHERE id NOT IN (SELECT platform_id FROM expense WHERE platform_id IS NOT NULL);

DELETE FROM payment_method
WHERE type <> 'UNKNOWN' AND id NOT IN (SELECT payment_method_id FROM account_entry WHERE payment_method_id IS NOT NULL);

DELETE FROM balance_snapshot WHERE snapshot_date < (SELECT start FROM period) OR snapshot_date >= (SELECT finish FROM period);

-- An account's own documents belong to no period.
DELETE FROM payment_source_attachment;

DELETE FROM attachment WHERE id NOT IN (
    SELECT attachment_id FROM expense_attachment UNION SELECT attachment_id FROM financial_transaction_attachment
    UNION SELECT attachment_id FROM item_attachment UNION SELECT logo_attachment_id FROM platform WHERE logo_attachment_id IS NOT NULL
    UNION SELECT icon_attachment_id FROM payment_source WHERE icon_attachment_id IS NOT NULL
    UNION SELECT icon_attachment_id FROM payment_method WHERE icon_attachment_id IS NOT NULL
    UNION SELECT icon_attachment_id FROM category WHERE icon_attachment_id IS NOT NULL
);

DELETE FROM audit_log WHERE entity_id NOT IN (
    SELECT id FROM financial_transaction UNION SELECT id FROM expense UNION SELECT id FROM item UNION SELECT id FROM platform
    UNION SELECT id FROM attachment UNION SELECT id FROM transaction_relationship
);

DELETE FROM sync_change;

DELETE FROM sqlite_sequence;

UPDATE sync_state SET value = '0' WHERE key = 'applying';

DROP TABLE temp.kept_transaction;

DROP TABLE temp.kept_balance;
