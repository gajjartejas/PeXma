package com.gajjartejas.expenses.data

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import com.gajjartejas.expenses.core.model.AttachmentRecord
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.BalanceKind
import com.gajjartejas.expenses.core.model.BalanceSnapshot
import com.gajjartejas.expenses.core.model.Budget
import com.gajjartejas.expenses.core.model.BudgetPeriod
import com.gajjartejas.expenses.core.model.Category
import com.gajjartejas.expenses.core.model.CategoryShare
import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.core.model.Classification
import com.gajjartejas.expenses.core.model.Conversion
import com.gajjartejas.expenses.core.model.Entry
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.Expense
import com.gajjartejas.expenses.core.model.DocumentTag
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseLine
import com.gajjartejas.expenses.core.model.ExpenseNecessity
import com.gajjartejas.expenses.core.model.ExpensePredictability
import com.gajjartejas.expenses.core.model.ExpenseStatus
import com.gajjartejas.expenses.core.model.Item
import com.gajjartejas.expenses.core.model.ItemCategoryType
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.Link
import com.gajjartejas.expenses.core.model.MeasurementUnit
import com.gajjartejas.expenses.core.model.PaymentMethod
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.PaymentSource
import com.gajjartejas.expenses.core.model.PaymentSourceStatus
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.Platform
import com.gajjartejas.expenses.core.model.RecordIcon
import com.gajjartejas.expenses.core.model.RecurringExpense
import com.gajjartejas.expenses.core.model.RecurringExpenseStatus
import com.gajjartejas.expenses.core.model.RelationshipType
import com.gajjartejas.expenses.core.model.TransactionStatus
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.model.Valuation
import com.gajjartejas.expenses.core.model.ValuationStatus
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.db.LedgerDb
import java.time.LocalDate
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Reads the ledger into a [LedgerSnapshot]. Purchases and their parts are read in small steps, and text that repeats on
 * thousands of records, such as an account's ID, is kept once. That is what lets a ledger of a hundred thousand purchases
 * fit in the memory of a phone app. With more than one of [workers], tables are read side by side.
 */
class LedgerSnapshotLoader(private val db: LedgerDb, private val driver: SqlDriver, private val workers: Int = 1) {
    private val texts = ConcurrentHashMap<String, String>()
    private val dates = ConcurrentHashMap<String, LocalDate>()
    private val lists = ConcurrentHashMap<String, List<String>>()
    private val classifications = ConcurrentHashMap<Classification, Classification>()

    /**
     * Reads everything. Saving goes on meanwhile, so the tables may be read at slightly different moments. The journal
     * settles that: whatever changed since the start is read again at the end, in one transaction.
     */
    fun load(): LedgerSnapshot {
        val seq = lastChange()
        val pool = if (workers > 1) Executors.newFixedThreadPool(workers) else null
        try {
            val run = Side { task -> pool?.submit(Callable(task)) ?: CompletableFuture.completedFuture(task()) }
            val expenseParts = ExpenseParts(null, run)
            val eventParts = EventParts(null, run)
            val links = run.start { links(null) }
            val expenses = expenses(null, expenseParts)
            val events = events(null, eventParts, Index.of(expenses) { it.id })
            val whole = small(LedgerSnapshot.EMPTY, ALL_SMALL, LedgerRecords.of(expenses, events, links.get()), seq)
            return if (lastChange() == seq) whole else update(whole)
        } finally {
            pool?.shutdownNow()
        }
    }

    /** The next copy after [old]. Reads only what the journal lists as changed since then. */
    fun update(old: LedgerSnapshot): LedgerSnapshot = db.transactionWithResult {
        val changed = HashMap<String, MutableList<String>>()
        var count = 0
        query("SELECT kind, record_id FROM sync_change WHERE seq > ${old.seq} AND kind <> 'audit' LIMIT $MANY") {
            changed.getOrPut(it.getString(0)!!) { mutableListOf() } += it.getString(1)!!
            count++
        }
        if (count >= MANY) return@transactionWithResult LedgerSnapshotLoader(db, driver).load()
        val expenseIds = changed["expense"].orEmpty()
        val eventIds = changed["transaction"].orEmpty()
        val linkIds = changed["relationship"].orEmpty()
        val inTurn = Side { task -> CompletableFuture.completedFuture(task()) }
        val expenses = expenseIds.associateWith { null as Expense? } + expenses(expenseIds, ExpenseParts(expenseIds, inTurn)).associateBy { it.id }
        val events = eventIds.associateWith { null as LedgerEvent? } + events(eventIds, EventParts(eventIds, inTurn), old.expenseById.with(expenses)).associateBy { it.id }
        val links = linkIds.associateWith { null as Link? } + links(linkIds).associateBy { it.id }
        small(old, changed.keys, old.records.with(expenses, events, links), lastChange())
    }

    // Reading ---------------------------------------------------------------------------------------------------------

    private fun query(sql: String, values: List<String> = emptyList(), read: (SqlCursor) -> Unit) {
        driver.executeQuery(null, sql, { cursor ->
            while (cursor.next().value) read(cursor)
            QueryResult.Unit
        }, values.size) { values.forEachIndexed(::bindString) }.value
    }

    /**
     * Reads every row of a table, or those that belong to [ids]. Android reopens a long result for each part it reads and
     * steps over the earlier rows again, so a whole table is asked for in parts that continue after the last row.
     */
    private fun rows(table: String, columns: String, key: String, ids: List<String>?, read: (SqlCursor) -> Unit) {
        if (ids != null) {
            ids.chunked(MAX_VALUES).forEach { part ->
                query("SELECT 0, $columns FROM $table WHERE $key IN (${part.joinToString { "?" }}) ORDER BY rowid", part, read)
            }
            return
        }
        var last = Long.MIN_VALUE
        do {
            var found = 0
            query("SELECT rowid, $columns FROM $table WHERE rowid > $last ORDER BY rowid LIMIT $STEP") {
                last = it.getLong(0)!!
                found++
                read(it)
            }
        } while (found == STEP)
    }

    private fun lastChange(): Long {
        var seq = 0L
        query("SELECT max(seq) FROM sync_change") { seq = it.getLong(0) ?: 0 }
        return seq
    }

    private fun shared(text: String): String = texts.getOrPut(text) { text }
    private fun shared(date: String?): LocalDate = date!!.let { dates.getOrPut(it) { Iso.parseDate(it) } }
    private fun instant(value: String?) = value?.let(Iso::parseInstant)

    private fun classification(f: String?, p: String?, n: String?): Classification? {
        if (f == null || p == null || n == null) return null
        val value = Classification(ExpenseFrequency.valueOf(f), ExpensePredictability.valueOf(p), ExpenseNecessity.valueOf(n))
        return classifications.getOrPut(value) { value }
    }

    /** The values that belong to each owner, such as an expense's categories. */
    private fun lists(table: String, owner: String, value: String, ids: List<String>?, share: Boolean = false): HashMap<String, List<String>> {
        val found = HashMap<String, List<String>>()
        rows(table, "$owner, $value", owner, ids) {
            val text = it.getString(2)!!
            val one = if (share) lists.getOrPut(text) { listOf(shared(text)) } else listOf(text)
            found.merge(it.getString(1)!!, one) { a, b -> a + b }
        }
        return found
    }

    private fun <T> HashMap<String, List<T>>.add(owner: String, value: T) { merge(owner, listOf(value)) { a, b -> a + b } }

    /** Takes the parts out as it goes, so they are not held twice. */
    private fun <T> HashMap<String, List<T>>.take(id: String): List<T> = remove(id) ?: emptyList()

    /** Starts reading something, perhaps while other things are read. */
    private class Side(private val submit: (() -> Any) -> Future<Any>) {
        @Suppress("UNCHECKED_CAST")
        fun <T : Any> start(task: () -> T): Future<T> = submit(task) as Future<T>
    }

    private inner class ExpenseParts(ids: List<String>?, run: Side) {
        val categories = run.start { lists("expense_category", "expense_id", "category_id", ids, share = true) }
        val files = run.start { lists("expense_attachment", "expense_id", "attachment_id", ids) }
        val lines = run.start {
            HashMap<String, List<ExpenseLine>>().also { lines ->
                rows("expense_item", "expense_id, item_id, quantity, unit_price_minor, currency, discount_minor, notes", "expense_id", ids) {
                    lines.add(it.getString(1)!!, ExpenseLine(shared(it.getString(2)!!), it.getDouble(3)!!, it.getLong(4), it.getString(5)?.let(::shared), it.getLong(6), it.getString(7)))
                }
            }
        }
    }

    private fun expenses(ids: List<String>?, parts: ExpenseParts): List<Expense> {
        val categories = parts.categories.get()
        val files = parts.files.get()
        val lines = parts.lines.get()
        val found = ArrayList<Expense>()
        rows("expense", "id, title, date, platform_id, frequency, predictability, necessity, description, status, is_subscription, archived_at", "id", ids) {
            val id = it.getString(1)!!
            found += Expense(
                id = id, title = it.getString(2)!!, date = shared(it.getString(3)), platformId = it.getString(4)?.let(::shared),
                classification = classification(it.getString(5), it.getString(6), it.getString(7)), description = it.getString(8),
                status = ExpenseStatus.valueOf(it.getString(9)!!), isSubscription = it.getLong(10)?.let { v -> v == 1L }, archivedAt = instant(it.getString(11)),
                categoryIds = categories.take(id), lines = lines.take(id), attachmentIds = files.take(id),
            )
        }
        return found
    }

    private inner class EventParts(ids: List<String>?, run: Side) {
        val entries = run.start {
            HashMap<String, List<Entry>>().also { entries ->
                rows("account_entry", "transaction_id, payment_source_id, direction, amount_minor, currency, payment_method_id", "transaction_id", ids) {
                    entries.add(it.getString(1)!!, Entry(shared(it.getString(2)!!), EntryDirection.valueOf(it.getString(3)!!), it.getLong(4)!!, shared(it.getString(5)!!), it.getString(6)?.let(::shared)))
                }
            }
        }
        val shares = run.start {
            HashMap<String, List<CategoryShare>>().also { shares ->
                rows("category_allocation", "transaction_id, category_id, currency, amount_minor", "transaction_id", ids) {
                    shares.add(it.getString(1)!!, CategoryShare(shared(it.getString(2)!!), shared(it.getString(3)!!), it.getLong(4)!!))
                }
            }
        }
        val labels = run.start { lists("transaction_category", "transaction_id", "category_id", ids, share = true) }
        val files = run.start { lists("financial_transaction_attachment", "financial_transaction_id", "attachment_id", ids) }
        val valuations = run.start {
            HashMap<String, List<Valuation>>().also { valuations ->
                rows("budget_valuation", "transaction_id, budget_currency, status, equivalent_minor", "transaction_id", ids) {
                    valuations.add(it.getString(1)!!, Valuation(shared(it.getString(2)!!), ValuationStatus.valueOf(it.getString(3)!!), it.getLong(4)))
                }
            }
        }
        val conversions = run.start {
            HashMap<String, Conversion>().also { conversions ->
                rows(
                    "account_conversion", "transaction_id, original_amount_minor, original_currency, converted_amount_minor, converted_currency, exchange_rate, conversion_date, conversion_source",
                    "transaction_id", ids,
                ) {
                    conversions[it.getString(1)!!] = Conversion(it.getLong(2)!!, shared(it.getString(3)!!), it.getLong(4)!!, shared(it.getString(5)!!), it.getString(6)!!, instant(it.getString(7)), it.getString(8))
                }
            }
        }
    }

    private fun events(ids: List<String>?, parts: EventParts, expenses: Index<Expense>): List<LedgerEvent> {
        val entries = parts.entries.get()
        val shares = parts.shares.get()
        val labels = parts.labels.get()
        val files = parts.files.get()
        val valuations = parts.valuations.get()
        val conversions = parts.conversions.get()
        val found = ArrayList<LedgerEvent>()
        rows(
            "financial_transaction",
            "id, external_transaction_id, type, status, amount_minor, currency, transaction_date, posted_date, expense_id, description, notes, created_at, archived_at", "id", ids,
        ) {
            val id = it.getString(1)!!
            val date = it.getString(7)!!
            val posted = it.getString(8)
            val created = it.getString(12)!!
            val on = Iso.parseInstant(date)
            val expense = it.getString(9)?.let { e -> expenses[e] }
            val description = it.getString(10)
            found += LedgerEvent(
                id = id, externalId = it.getString(2), type = TransactionType.valueOf(it.getString(3)!!), status = TransactionStatus.valueOf(it.getString(4)!!),
                amountMinor = it.getLong(5)!!, currency = shared(it.getString(6)!!), transactionDate = on,
                postedDate = if (posted == date) on else instant(posted), expenseId = expense?.id ?: it.getString(9),
                description = if (description == expense?.title) expense?.title else description, notes = it.getString(11),
                createdAt = if (created == date) on else Iso.parseInstant(created), archivedAt = instant(it.getString(13)),
                entries = entries.take(id), categoryLabels = labels.take(id), allocations = shares.take(id).sortedById(),
                conversion = conversions.remove(id), valuations = valuations.take(id), attachmentIds = files.take(id),
            )
        }
        return found
    }

    private fun List<CategoryShare>.sortedById() = if (size < 2) this else sortedBy { it.categoryId }

    private fun links(ids: List<String>?): List<Link> {
        val found = ArrayList<Link>()
        rows("transaction_relationship", "id, source_transaction_id, target_transaction_id, type, description", "id", ids) {
            found += Link(it.getString(1)!!, it.getString(2)!!, it.getString(3)!!, RelationshipType.valueOf(it.getString(4)!!), it.getString(5))
        }
        return found
    }

    // Records that stay few ---------------------------------------------------------------------------------------------

    /** Reads again each kind of record in [changed] and keeps the rest of [old]. */
    private fun small(old: LedgerSnapshot, changed: Set<String>, records: LedgerRecords, seq: Long): LedgerSnapshot {
        fun <T> reread(kind: String, kept: T, read: () -> T): T = if (kind in changed) read() else kept
        return LedgerSnapshot(
            sources = reread("payment_source", old.sources, ::sources),
            methods = reread("payment_method", old.methods) {
                db.accountsQueries.allMethods().executeAsList().map { PaymentMethod(shared(it.id), it.name, PaymentMethodType.valueOf(it.type), icon(it.icon, it.icon_attachment_id), instant(it.archived_at)) }
            },
            categories = reread("category", old.categories) {
                db.catalogQueries.allCategories().executeAsList().map {
                    Category(shared(it.id), it.name, it.parent_id, CategoryType.valueOf(it.type), icon(it.icon, it.icon_attachment_id), it.color, it.description, instant(it.archived_at))
                }
            },
            platforms = reread("platform", old.platforms) {
                db.catalogQueries.allPlatforms().executeAsList().map { Platform(shared(it.id), it.name, it.website, icon(it.icon, it.logo_attachment_id), it.description, instant(it.archived_at)) }
            },
            items = reread("item", old.items, ::items),
            budgets = reread("budget", old.budgets) {
                db.planningQueries.allBudgets().executeAsList().map {
                    Budget(
                        it.id, it.name, it.amount_minor, it.currency, it.category_id, it.time_zone, BudgetPeriod.valueOf(it.period),
                        Iso.parseDate(it.start_date), it.end_date?.let(Iso::parseDate), it.is_active == 1L, instant(it.archived_at),
                    )
                }
            },
            recurring = reread("recurring", old.recurring, ::recurring),
            snapshots = reread("snapshot", old.snapshots) {
                db.accountsQueries.allSnapshots().executeAsList().map {
                    BalanceSnapshot(it.id, it.payment_source_id, it.balance_minor, it.currency, Iso.parseInstant(it.snapshot_date), it.description)
                }
            },
            attachments = reread("attachment", old.attachments) {
                db.libraryQueries.allAttachments().executeAsList().map {
                    AttachmentRecord(
                        it.id, it.file_name, it.local_path, it.mime_type, AttachmentType.valueOf(it.type), it.size_bytes,
                        it.checksum, it.thumbnail_path, it.description, Iso.parseInstant(it.created_at),
                        DocumentTag.of(it.tag),
                    )
                }
            },
            sourceAttachments = reread("payment_source", old.sourceAttachments) {
                db.libraryQueries.allSourceAttachments().executeAsList().groupBy({ it.payment_source_id }, { it.attachment_id })
            },
            settings = reread("setting", old.settings) { db.syncQueries.allSettings().executeAsList().associate { it.key to it.value_ } },
            records = records, seq = seq,
        )
    }

    private fun icon(name: String?, attachment: String?) = if (name == null && attachment == null) RecordIcon.NONE else RecordIcon(name, attachment)

    private fun sources() = db.accountsQueries.allSources().executeAsList().map {
        PaymentSource(
            id = shared(it.id), name = it.name, type = PaymentSourceType.valueOf(it.type),
            balanceKind = BalanceKind.valueOf(it.balance_kind), institution = it.institution_name,
            maskedNumber = it.masked_number, currency = it.currency, openingBalanceMinor = it.opening_balance_minor,
            creditLimitMinor = it.credit_limit_minor, billDay = it.bill_date?.toInt(), dueDay = it.bill_payment_due_date?.toInt(),
            description = it.description, status = PaymentSourceStatus.valueOf(it.status), icon = icon(it.icon, it.icon_attachment_id),
            createdAt = Iso.parseInstant(it.created_at), archivedAt = instant(it.archived_at),
        )
    }

    private fun items(): List<Item> {
        val categories = lists("item_category", "item_id", "category_id", null, share = true)
        val files = lists("item_attachment", "item_id", "attachment_id", null)
        return db.catalogQueries.allItems().executeAsList().map {
            Item(
                id = shared(it.id), name = it.name, company = it.company, category = ItemCategoryType.valueOf(it.category),
                quantity = it.quantity, weight = it.weight, weightUnit = it.weight_unit?.let(MeasurementUnit::valueOf),
                size = it.size, sizeUnit = it.size_unit?.let(MeasurementUnit::valueOf), isVirtual = it.is_virtual == 1L,
                classification = classification(it.frequency, it.predictability, it.necessity)!!,
                description = it.description, validUntil = it.valid_until?.let(Iso::parseDate), icon = icon(it.icon, null), archivedAt = instant(it.archived_at),
                catalogCategoryIds = categories.take(it.id), attachmentIds = files.take(it.id),
            )
        }
    }

    private fun recurring() = db.planningQueries.allRecurring().executeAsList().map {
        RecurringExpense(
            id = it.id, expenseId = it.expense_id, expectedAmountMinor = it.expected_amount_minor, currency = it.currency,
            frequency = ExpenseFrequency.valueOf(it.frequency), customIntervalDays = it.custom_interval_days?.toInt(),
            startDate = Iso.parseDate(it.start_date), endDate = it.end_date?.let(Iso::parseDate),
            nextDueDate = Iso.parseDate(it.next_due_date), sourceId = it.payment_source_id,
            autoRenewal = it.auto_renewal?.let { v -> v == 1L }, status = RecurringExpenseStatus.valueOf(it.status),
            reminderDaysBefore = it.reminder_days_before?.toInt(),
        )
    }

    private companion object {
        /** Rows per step. They fit the 2 MB that Android reads at a time. */
        const val STEP = 4_000

        /** SQLite on Android 8 accepts up to 999 values in a statement. */
        const val MAX_VALUES = 900

        /** With this many changes, reading everything again is quicker. */
        const val MANY = 20_000

        val ALL_SMALL = setOf("payment_source", "payment_method", "category", "platform", "item", "budget", "recurring", "snapshot", "attachment", "setting")
    }
}
