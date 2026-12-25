# Mobile expense database

Use one SQLite database in the app’s private storage on Android and iOS. This design assumes one personal ledger per database file. Both platforms use the same [initial migration](001_initial.sql). Store receipts and photos as files in app-managed storage and save their relative paths in SQLite.

![Core ledger relationships](ledger-diagram.png)

## Table map

| Area | Tables | Purpose |
| --- | --- | --- |
| Accounts | payment_source, payment_method, account_entry, balance_snapshot | One source owns each balance. Each entry belongs to one event and one account. A snapshot records an observed balance at a point in time. |
| Financial events | financial_transaction, transaction_relationship, account_conversion | Record the original event, connect rewards, fees and reversals, and preserve actual bank conversions. |
| Purchases | expense, platform, item, item_category, expense_item, recurring_expense | One expense can have several payments and items. The item association records purchase-specific quantity and price. Recurrences represent expectations. |
| Budgets | category, budget, transaction_category, expense_category, category_allocation, budget_valuation | Labels support filtering. Allocations hold amounts. Valuations hold reporting equivalents for each currency. |
| Files and history | attachment, item_attachment, expense_attachment, payment_source_attachment, financial_transaction_attachment, audit_log | Foreign keys link files to their owners. Audit entries retain entity identifiers and before/after values. |

## Opening the database

Enable foreign keys on **every connection**, before starting a transaction. Read `PRAGMA user_version` at startup. On a new empty database at version 0, execute the entire migration once on one connection. It opens and commits its own transaction and sets version 1. Roll back on an error. After version 1, apply [the mobile migration](002_mobile.sql) to reach version 2. Run both migrations in order on a fresh install. Then apply [the sync migration](003_sync.sql) to reach version 3, [the icon migration](004_icons.sql) to reach version 4, and [the document tag migration](005_document_tags.sql) to reach version 5. Open version 5 directly. Future upgrades use ordered migrations that preserve existing records. The mobile migration normalizes card suffixes, adds searchable item categories and leaves older subscription classifications unknown.

Generate UUID v4 identifiers in the application. Use integer minor units within JavaScript’s safe integer range. Bind amounts as integers. Store instants as normalized UTC ISO 8601 strings and calendar dates as YYYY-MM-DD. The application supplies creation and modification times. A populated archived_at supplies the entity’s archive flag. Category and attachment arrays in TypeScript are projections of association rows.

## Financial writes

The application’s ledger writer must check rules involving several rows inside a single SQLite write transaction. Start with BEGIN IMMEDIATE, write the related rows, validate the complete event, write its audit record and commit. Roll back the whole operation if validation fails. Use stable event and child IDs when retrying a write. Check existing contents on a retry so a posted movement is applied once.

- **Post an event.** Require its posting date and all account entries before commit. A purchase has a debit and cashback has a credit. Bank-funded payments identify the payment method, including UNKNOWN when needed. Use the account entry for balances and the transaction amount for purchase reporting. Query the account_balance view for posted balances. Archiving preserves the posting. Correct a posted movement with a linked correction.
- **Transfer funds.** Validate one debit and one credit on distinct owned accounts under the same transaction. The sending entry matches the original amount and currency. For an INR-to-USD transfer, the two entries can be 850000 paise and 10000 cents. Exclude transfer principal and credit card bill repayments from spending. Record a separately charged fee as its own event.
- **Allocate spending.** Validate that a categorized purchase’s primary shares sum to its amount. Store amounts per transaction, category and currency. When dividing a credit or a saved equivalent, round down and distribute residual minor units by descending fractional remainder, breaking ties by category ID. Sum eligible events once for overall spending, even when several shares or labels exist.
- **Link rewards.** Insert the credit and its CASHBACK_FOR link when both are known. A posted unlinked reward can be linked later. A cashback reversal uses REVERSAL_OF, a debit, and the remaining reversible amount. Validate cumulative reversals in the original currency. Preserve the exact credited category shares on a full reversal. Relinking recalculates affected credit and reversal shares together and retains their posting dates. Validate acyclic link types and category ancestry on edits. Preserve the types of transactions referenced by existing links.
- **Value a budget.** Reuse the original or billed amount when its currency matches the budget. Otherwise keep a pending or saved valuation per event and reporting currency. Expose a known subtotal and an incomplete flag while any eligible conversion is missing. Saving an equivalent fills the original posting period without another account entry. Group postings using the budget’s IANA time zone. Include a cashback credit in its receipt period and a reversal in the period taken back.

## Changes for sync

[The sync migration](003_sync.sql) adds `sync_change`, which holds the latest change to each record, and triggers that keep it current. A record is a root row with its parts, so changing an account entry marks its transaction. Deleting a link leaves a row with `deleted = 1`. Set `sync_state.applying` to `1` while writing changes received from another device, so they are not reported as local ones.

The server compares `changed_at`. The newest change wins and replaces the whole record, and devices take the server’s answer. Default categories and settings that nobody has edited keep the time `1970-01-01T00:00:00.000Z`, so a new installation never replaces a saved change. `app_setting` holds the reporting currency and time zone, which every device must share to show the same totals.

Accounts, expenses and payments are archived, never deleted, and the server refuses to delete them. The only exception is the example ledger, whose fixed IDs are listed in [example-ids.json](../shared/example-ids.json). A record that another one still refers to stays on every device.

## Exports

Both apps run these scripts on a copy of the ledger, never on the ledger itself. [One](export-whole.sql) turns it into a ledger that has never synced, which the phone can restore. [The other](export-period.sql) cuts it down to a period, for reading: it keeps the period’s transactions with the purchases they belong to, and changes the opening balances so that the closing ones are right.

## Icons

A category, merchant, account, payment method or item can have an `icon`: a name from [the shared list](../shared/icons.json) or an emoji. All but items can have a picture instead, stored as an attachment. An app that does not know a name shows its usual icon. Both apps draw the icons of the list themselves, so add a new one to the list and to both apps.

## Worked postings

| Event | Account movement | Budget effect |
| --- | --- | --- |
| March purchase of ₹1,000, split 70/30 | Bank debit of 100000 paise | March groceries +₹700, household +₹300 |
| April cashback of ₹5 | Wallet credit of 500 paise | April groceries −₹3.50, household −₹1.50 |
| May full reversal | Wallet debit of 500 paise | May groceries +₹3.50, household +₹1.50 |
| US$10 purchase, INR value pending | USD account debit of 1000 cents | Original month’s INR subtotal is incomplete |
| INR equivalent of ₹850 saved later | No account movement | Original month includes 85000 paise once |

The SQL enforces references, per-row amount and currency constraints, unique allocations and valuation keys, and cashback link direction. The ledger writer owns aggregate and lifecycle checks such as balanced allocation totals, complete transfers and reversal limits.

## Test with a large ledger

[large-ledger.sql](../shared/large-ledger.sql) fills a new ledger with made-up purchases. Replace `PURCHASES` with a number first. Both apps use it in their tests, with a few thousand purchases.

To try every screen of the phone app with 100,000 purchases, give the test app such a ledger and run `LargeLedgerScreensTest`. It reports how long each screen takes and fails if one freezes for five seconds. The test app (`com.gajjartejas.expenses.debug`) has its own data, so it is safe beside the real one. With an ordinary ledger the test is skipped.
