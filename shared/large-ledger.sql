-- A made-up ledger for load tests, used by the phone app and the web app. Run it on a new ledger that has its default
-- categories, after replacing PURCHASES with a number such as 100000. Everything follows from the row number, so the
-- same count always gives the same records and totals. Purchases are spread evenly from January 2017 to December 2026.
-- One purchase in 10 has cashback, one in 100 is in dollars, and one in 200 is archived.

CREATE TEMP TABLE big_category AS
SELECT (SELECT count(*) FROM category b WHERE b.type = 'EXPENSE' AND b.id < a.id) AS place, a.id FROM category a WHERE a.type = 'EXPENSE';

CREATE TEMP TABLE big AS
WITH RECURSIVE i(n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM i WHERE n + 1 < PURCHASES)
SELECT n,
    printf('%08x-0001-4000-8000-%012x', (n * 2654435761 + 1) % 4294967296, n) AS expense,
    printf('%08x-0002-4000-8000-%012x', (n * 2654435761 + 2) % 4294967296, n) AS purchase,
    strftime('%Y-%m-%dT%H:%M:%fZ', '2017-01-01', '+' || (n * 5247360 / PURCHASES) || ' minutes') AS at,
    ((n * 7919) % 9900 + 100) * CASE WHEN n % 50 = 7 THEN 1000 ELSE 10 END AS amount,
    CASE WHEN n % 100 = 99 THEN 'USD' ELSE 'INR' END AS currency,
    CASE WHEN n % 100 = 99 THEN 11 ELSE (n * 31) % 11 END AS account,
    (n * 104729) % 400 AS merchant,
    (n * 1299709) % 2000 AS item,
    (n * 15485863) % (SELECT count(*) FROM big_category) AS category,
    CASE WHEN n % 200 = 150 THEN 1 ELSE 0 END AS archived
FROM i;

CREATE UNIQUE INDEX temp.big_n ON big(n);

INSERT INTO payment_source(id, name, type, balance_kind, institution_name, masked_number, currency, opening_balance_minor, status, created_at, updated_at)
WITH RECURSIVE i(n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM i WHERE n < 11)
SELECT printf('%08x-0003-4000-8000-%012x', n, n), CASE WHEN n = 11 THEN 'Load test USD' ELSE 'Load test account ' || (n + 1) END,
    CASE WHEN n < 4 THEN 'CREDIT_CARD' ELSE 'BANK_ACCOUNT' END, CASE WHEN n < 4 THEN 'LIABILITY' ELSE 'ASSET' END,
    'Load test bank', printf('%04d', 4000 + n), CASE WHEN n = 11 THEN 'USD' ELSE 'INR' END, 0, 'ACTIVE', '2017-01-01T00:00:00.000Z', '2017-01-01T00:00:00.000Z' FROM i;

INSERT INTO payment_method(id, name, type, created_at, updated_at)
VALUES ('00000001-0004-4000-8000-000000000001', 'Load test UPI', 'UPI', '2017-01-01T00:00:00.000Z', '2017-01-01T00:00:00.000Z');

INSERT INTO platform(id, name, website, created_at, updated_at)
WITH RECURSIVE i(n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM i WHERE n < 399)
SELECT printf('%08x-0005-4000-8000-%012x', n, n), 'Merchant ' || (n + 1), 'https://merchant' || (n + 1) || '.example', '2017-01-01T00:00:00.000Z', '2017-01-01T00:00:00.000Z' FROM i;

INSERT INTO item(id, name, company, category, quantity, is_virtual, frequency, predictability, necessity, created_at, updated_at)
WITH RECURSIVE i(n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM i WHERE n < 1999)
SELECT printf('%08x-0006-4000-8000-%012x', n, n), 'Item ' || (n + 1), 'Maker ' || (n % 90 + 1), 'PHYSICAL', 1.0, 0, 'ONE_TIME', 'PLANNED', 'IMPORTANT', '2017-01-01T00:00:00.000Z', '2017-01-01T00:00:00.000Z' FROM i;

INSERT INTO item_category(item_id, category_id)
SELECT i.id, c.id FROM item i JOIN big_category c ON c.place = i.rowid % (SELECT count(*) FROM big_category) WHERE i.name LIKE 'Item %';

INSERT INTO expense(id, title, date, platform_id, frequency, predictability, necessity, description, status, created_at, updated_at, archived_at, is_subscription)
SELECT expense, 'Merchant ' || (merchant + 1) || ' order ' || (n + 1), substr(at, 1, 10), printf('%08x-0005-4000-8000-%012x', merchant, merchant), 'ONE_TIME', 'PLANNED',
    CASE n % 4 WHEN 0 THEN 'ESSENTIAL' WHEN 1 THEN 'IMPORTANT' WHEN 2 THEN 'OPTIONAL' ELSE 'AVOIDABLE' END,
    CASE WHEN n % 3 = 0 THEN 'A note about order ' || (n + 1) || ', kept for the warranty' END, 'COMPLETED', at, at, CASE WHEN archived THEN at END, n % 40 = 0 FROM big;

INSERT INTO expense_item(expense_id, item_id, quantity, unit_price_minor, currency)
SELECT expense, printf('%08x-0006-4000-8000-%012x', item, item), 1.0, amount, currency FROM big;

INSERT INTO expense_category(expense_id, category_id) SELECT expense, c.id FROM big JOIN big_category c ON c.place = big.category;

INSERT INTO financial_transaction(id, type, status, amount_minor, currency, transaction_date, posted_date, expense_id, description, created_at, updated_at)
SELECT purchase, 'PURCHASE', 'POSTED', amount, currency, at, at, expense, 'Merchant ' || (merchant + 1) || ' order ' || (n + 1), at, at FROM big;

INSERT INTO account_entry(id, transaction_id, payment_source_id, direction, amount_minor, currency, payment_method_id, created_at, updated_at)
SELECT printf('%08x-0007-4000-8000-%012x', (n * 2654435761 + 7) % 4294967296, n), purchase, printf('%08x-0003-4000-8000-%012x', account, account), 'DEBIT', amount, currency,
    CASE WHEN account >= 4 THEN '00000001-0004-4000-8000-000000000001' END, at, at FROM big;

INSERT INTO transaction_category(transaction_id, category_id) SELECT purchase, c.id FROM big JOIN big_category c ON c.place = big.category;

INSERT INTO category_allocation(id, transaction_id, category_id, currency, amount_minor, created_at, updated_at)
SELECT printf('%08x-0008-4000-8000-%012x', (n * 2654435761 + 8) % 4294967296, n), purchase, c.id, currency, amount, at, at FROM big JOIN big_category c ON c.place = big.category;

INSERT INTO budget_valuation(transaction_id, budget_currency, status, equivalent_minor) SELECT purchase, 'INR', 'SAVED', amount * 85 FROM big WHERE currency = 'USD';

INSERT INTO financial_transaction(id, type, status, amount_minor, currency, transaction_date, posted_date, description, created_at, updated_at)
SELECT printf('%08x-0009-4000-8000-%012x', (n * 2654435761 + 9) % 4294967296, n), 'CASHBACK', 'POSTED', amount / 100, currency, at, at, NULL, at, at FROM big WHERE n % 10 = 3;

INSERT INTO account_entry(id, transaction_id, payment_source_id, direction, amount_minor, currency, payment_method_id, created_at, updated_at)
SELECT printf('%08x-000a-4000-8000-%012x', (n * 2654435761 + 10) % 4294967296, n), printf('%08x-0009-4000-8000-%012x', (n * 2654435761 + 9) % 4294967296, n),
    printf('%08x-0003-4000-8000-%012x', account, account), 'CREDIT', amount / 100, currency, CASE WHEN account >= 4 THEN '00000001-0004-4000-8000-000000000001' END, at, at FROM big WHERE n % 10 = 3;

INSERT INTO category_allocation(id, transaction_id, category_id, currency, amount_minor, created_at, updated_at)
SELECT printf('%08x-000b-4000-8000-%012x', (n * 2654435761 + 11) % 4294967296, n), printf('%08x-0009-4000-8000-%012x', (n * 2654435761 + 9) % 4294967296, n), c.id, currency, amount / 100, at, at
FROM big JOIN big_category c ON c.place = big.category WHERE n % 10 = 3;

INSERT INTO transaction_relationship(id, source_transaction_id, target_transaction_id, type, created_at, updated_at)
SELECT printf('%08x-000c-4000-8000-%012x', (n * 2654435761 + 12) % 4294967296, n), printf('%08x-0009-4000-8000-%012x', (n * 2654435761 + 9) % 4294967296, n), purchase, 'CASHBACK_FOR', at, at
FROM big WHERE n % 10 = 3;

INSERT INTO audit_log(id, entity_type, entity_id, action, new_data, description, created_at, updated_at)
SELECT printf('%08x-000d-4000-8000-%012x', (n * 2654435761 + 13) % 4294967296, n), 'Expense', expense, 'CREATED',
    '{"title":"Merchant ' || (merchant + 1) || ' order ' || (n + 1) || '","amountMinor":' || amount || ',"currency":"' || currency || '","items":1}', 'Purchase saved', at, at FROM big;

INSERT INTO audit_log(id, entity_type, entity_id, action, new_data, description, created_at, updated_at)
SELECT printf('%08x-000e-4000-8000-%012x', (n * 2654435761 + 14) % 4294967296, n), 'FinancialTransaction', purchase, 'CREATED',
    '{"type":"PURCHASE","status":"POSTED","amountMinor":' || amount || ',"currency":"' || currency || '","transactionDate":"' || at || '","postedDate":"' || at || '","entries":[{"sourceId":"'
    || printf('%08x-0003-4000-8000-%012x', account, account) || '","direction":"DEBIT","amountMinor":' || amount || ',"currency":"' || currency || '","methodId":null}]}', 'Posted', at, at FROM big;

INSERT INTO budget(id, name, amount_minor, currency, category_id, time_zone, period, start_date, is_active, created_at, updated_at)
SELECT printf('%08x-000f-4000-8000-%012x', place, place), 'Load test budget ' || (place + 1), 50000000, 'INR', id, 'Asia/Kolkata', 'MONTHLY', '2017-01-01', 1, '2017-01-01T00:00:00.000Z', '2017-01-01T00:00:00.000Z' FROM big_category WHERE place < 10;

DROP TABLE big;

DROP TABLE big_category;
