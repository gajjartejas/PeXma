package com.gajjartejas.expenses.data

import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.core.model.AttachmentRecord
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.AuditAction
import com.gajjartejas.expenses.core.model.AuditEntry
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
import com.gajjartejas.expenses.core.model.RecurringExpense
import com.gajjartejas.expenses.core.model.RecurringExpenseStatus
import com.gajjartejas.expenses.core.model.RelationshipType
import com.gajjartejas.expenses.core.model.TransactionStatus
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.model.Valuation
import com.gajjartejas.expenses.core.model.ValuationStatus
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.db.LedgerDb
import com.gajjartejas.expenses.ledger.SharedSetting
import java.time.ZoneId

/**
 * An immutable, in-memory copy of the whole ledger. A personal ledger is small enough to load in full,
 * which lets reports, filters and screens share one consistent view. It is reloaded after every write.
 */
class LedgerSnapshot(
    val sources: List<PaymentSource>,
    val balances: Map<String, Long>,
    val methods: List<PaymentMethod>,
    val categories: List<Category>,
    val platforms: List<Platform>,
    val items: List<Item>,
    val expenses: List<Expense>,
    val events: List<LedgerEvent>,
    val links: List<Link>,
    val valuations: List<Valuation>,
    val budgets: List<Budget>,
    val recurring: List<RecurringExpense>,
    val snapshots: List<BalanceSnapshot>,
    val attachments: List<AttachmentRecord>,
    val attachmentOwners: Map<String, List<AttachmentOwner>>,
    val audit: List<AuditEntry>,
    /** Settings shared by every synced device. */
    val settings: Map<String, String> = emptyMap(),
) {
    val reportingCurrency: String get() = settings[SharedSetting.CURRENCY] ?: "INR"
    val reportingZone: ZoneId
        get() = settings[SharedSetting.ZONE]?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

    val sourceById by lazy { sources.associateBy { it.id } }
    val methodById by lazy { methods.associateBy { it.id } }
    val categoryById by lazy { categories.associateBy { it.id } }
    val platformById by lazy { platforms.associateBy { it.id } }
    val itemById by lazy { items.associateBy { it.id } }
    val expenseById by lazy { expenses.associateBy { it.id } }
    val eventById by lazy { events.associateBy { it.id } }
    val attachmentById by lazy { attachments.associateBy { it.id } }
    val linksFrom by lazy { links.groupBy { it.sourceId } }
    val linksTo by lazy { links.groupBy { it.targetId } }
    val eventsByExpense by lazy { events.filter { it.expenseId != null }.groupBy { it.expenseId!! } }
    val valuationsByEvent by lazy { valuations.groupBy { it.transactionId } }
    val childrenByCategory by lazy { categories.filter { it.parentId != null }.groupBy { it.parentId!! } }

    fun balanceOf(sourceId: String): Long = balances[sourceId] ?: sourceById[sourceId]?.openingBalanceMinor ?: 0L

    /** The category and all of its descendants. */
    fun withDescendants(categoryId: String): Set<String> {
        val result = linkedSetOf(categoryId)
        val queue = ArrayDeque(listOf(categoryId))
        while (queue.isNotEmpty()) {
            childrenByCategory[queue.removeFirst()].orEmpty().forEach { if (result.add(it.id)) queue += it.id }
        }
        return result
    }

    fun ancestors(categoryId: String): List<Category> {
        val result = mutableListOf<Category>()
        var current = categoryById[categoryId]?.parentId
        val seen = mutableSetOf<String>()
        while (current != null && seen.add(current)) {
            val c = categoryById[current] ?: break
            result += c
            current = c.parentId
        }
        return result
    }

    /** “Shopping › Electronics”. */
    fun categoryPath(categoryId: String): String {
        val c = categoryById[categoryId] ?: return "Uncategorized"
        return (ancestors(categoryId).reversed().map { it.name } + c.name).joinToString(" › ")
    }

    fun categoryName(categoryId: String?): String = categoryId?.let { categoryById[it]?.name } ?: "Uncategorized"

    /**
     * The purchase that an event relates to: a cashback's purchase, a refund's purchase, a correction's original,
     * or, for a cashback reversal, the purchase behind the reversed reward.
     */
    fun relatedPurchase(eventId: String, depth: Int = 0): LedgerEvent? {
        if (depth > 4) return null
        val event = eventById[eventId] ?: return null
        if (event.type == TransactionType.PURCHASE) return event
        val parentLink = linksFrom[eventId].orEmpty().firstOrNull { it.type in PARENT_LINKS } ?: return null
        return relatedPurchase(parentLink.targetId, depth + 1)
    }

    /** The expense an event belongs to directly, or through its related purchase. */
    fun effectiveExpense(event: LedgerEvent): Expense? =
        event.expenseId?.let { expenseById[it] } ?: relatedPurchase(event.id)?.expenseId?.let { expenseById[it] }

    fun attachmentsFor(owner: AttachmentOwner): List<AttachmentRecord> =
        attachments.filter { a -> attachmentOwners[a.id].orEmpty().contains(owner) }

    companion object {
        /** Link types whose target is the event's parent for reporting purposes. */
        val PARENT_LINKS = setOf(
            RelationshipType.CASHBACK_FOR, RelationshipType.REFUND_OF, RelationshipType.REVERSAL_OF,
            RelationshipType.ADJUSTMENT_OF, RelationshipType.FEE_FOR, RelationshipType.TAX_ON,
        )

        val EMPTY = LedgerSnapshot(
            emptyList(), emptyMap(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
            emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyMap(), emptyList(),
        )
    }
}

/** Reads every table and assembles a [LedgerSnapshot]. Runs in one read transaction for consistency. */
class LedgerSnapshotLoader(private val db: LedgerDb) {
    fun load(): LedgerSnapshot = db.transactionWithResult { loadInternal() }

    private fun instant(value: String?) = value?.let(Iso::parseInstant)

    private fun classification(f: String?, p: String?, n: String?): Classification? {
        if (f == null || p == null || n == null) return null
        return Classification(ExpenseFrequency.valueOf(f), ExpensePredictability.valueOf(p), ExpenseNecessity.valueOf(n))
    }

    private fun loadInternal(): LedgerSnapshot {
        val accounts = db.accountsQueries
        val ledger = db.ledgerQueries
        val expensesQ = db.expensesQueries
        val catalog = db.catalogQueries
        val planning = db.planningQueries
        val library = db.libraryQueries

        val sources = accounts.allSources().executeAsList().map {
            PaymentSource(
                id = it.id, name = it.name, type = PaymentSourceType.valueOf(it.type),
                balanceKind = BalanceKind.valueOf(it.balance_kind), institution = it.institution_name,
                maskedNumber = it.masked_number, currency = it.currency, openingBalanceMinor = it.opening_balance_minor,
                creditLimitMinor = it.credit_limit_minor, billDay = it.bill_date?.toInt(), dueDay = it.bill_payment_due_date?.toInt(),
                description = it.description, status = PaymentSourceStatus.valueOf(it.status),
                createdAt = Iso.parseInstant(it.created_at), archivedAt = instant(it.archived_at),
            )
        }
        val balances = accounts.allBalances().executeAsList().associate { it.payment_source_id to it.balance_minor }
        val methods = accounts.allMethods().executeAsList().map {
            PaymentMethod(it.id, it.name, PaymentMethodType.valueOf(it.type), instant(it.archived_at))
        }
        val categories = catalog.allCategories().executeAsList().map {
            Category(it.id, it.name, it.parent_id, CategoryType.valueOf(it.type), it.icon, it.color, it.description, instant(it.archived_at))
        }
        val platforms = catalog.allPlatforms().executeAsList().map {
            Platform(it.id, it.name, it.website, it.logo_attachment_id, it.description, instant(it.archived_at))
        }

        val owners = mutableMapOf<String, MutableList<AttachmentOwner>>()
        fun own(attachmentId: String, owner: AttachmentOwner) { owners.getOrPut(attachmentId) { mutableListOf() } += owner }
        val itemAttachments = catalog.allItemAttachments().executeAsList().onEach { own(it.attachment_id, AttachmentOwner(AttachmentOwner.Kind.ITEM, it.item_id)) }
            .groupBy({ it.item_id }, { it.attachment_id })
        val expenseAttachments = expensesQ.allExpenseAttachments().executeAsList().onEach { own(it.attachment_id, AttachmentOwner(AttachmentOwner.Kind.EXPENSE, it.expense_id)) }
            .groupBy({ it.expense_id }, { it.attachment_id })
        val txAttachments = ledger.allTransactionAttachments().executeAsList().onEach { own(it.attachment_id, AttachmentOwner(AttachmentOwner.Kind.TRANSACTION, it.financial_transaction_id)) }
            .groupBy({ it.financial_transaction_id }, { it.attachment_id })
        library.allSourceAttachments().executeAsList().forEach { own(it.attachment_id, AttachmentOwner(AttachmentOwner.Kind.SOURCE, it.payment_source_id)) }

        val itemCategories = catalog.allItemCategories().executeAsList().groupBy({ it.item_id }, { it.category_id })
        val items = catalog.allItems().executeAsList().map {
            Item(
                id = it.id, name = it.name, company = it.company, category = ItemCategoryType.valueOf(it.category),
                quantity = it.quantity, weight = it.weight, weightUnit = it.weight_unit?.let(MeasurementUnit::valueOf),
                size = it.size, sizeUnit = it.size_unit?.let(MeasurementUnit::valueOf), isVirtual = it.is_virtual == 1L,
                classification = classification(it.frequency, it.predictability, it.necessity)!!,
                description = it.description, validUntil = it.valid_until?.let(Iso::parseDate), archivedAt = instant(it.archived_at),
                catalogCategoryIds = itemCategories[it.id].orEmpty(), attachmentIds = itemAttachments[it.id].orEmpty(),
            )
        }

        val expenseLines = expensesQ.allExpenseItems().executeAsList().groupBy { it.expense_id }
        val expenseCategories = expensesQ.allExpenseCategories().executeAsList().groupBy({ it.expense_id }, { it.category_id })
        val expenses = expensesQ.allExpenses().executeAsList().map {
            Expense(
                id = it.id, title = it.title, date = Iso.parseDate(it.date), platformId = it.platform_id,
                classification = classification(it.frequency, it.predictability, it.necessity), description = it.description,
                status = ExpenseStatus.valueOf(it.status), isSubscription = it.is_subscription?.let { v -> v == 1L },
                createdAt = Iso.parseInstant(it.created_at), archivedAt = instant(it.archived_at),
                categoryIds = expenseCategories[it.id].orEmpty(),
                lines = expenseLines[it.id].orEmpty().map { l ->
                    ExpenseLine(l.item_id, l.quantity, l.unit_price_minor, l.currency, l.discount_minor, l.notes)
                },
                attachmentIds = expenseAttachments[it.id].orEmpty(),
            )
        }

        val entries = ledger.allEntries().executeAsList().map {
            Entry(it.id, it.transaction_id, it.payment_source_id, EntryDirection.valueOf(it.direction), it.amount_minor, it.currency, it.payment_method_id)
        }.groupBy { it.transactionId }
        val labels = ledger.allTransactionCategories().executeAsList().groupBy({ it.transaction_id }, { it.category_id })
        val allocations = ledger.allAllocations().executeAsList().map { CategoryShare(it.category_id, it.currency, it.amount_minor) to it.transaction_id }
            .groupBy({ it.second }, { it.first })
        val conversions = ledger.allConversions().executeAsList().associate {
            it.transaction_id to Conversion(
                it.original_amount_minor, it.original_currency, it.converted_amount_minor, it.converted_currency,
                it.exchange_rate, instant(it.conversion_date), it.conversion_source,
            )
        }
        val events = ledger.allTransactions().executeAsList().map {
            LedgerEvent(
                id = it.id, externalId = it.external_transaction_id, type = TransactionType.valueOf(it.type),
                status = TransactionStatus.valueOf(it.status), amountMinor = it.amount_minor, currency = it.currency,
                transactionDate = Iso.parseInstant(it.transaction_date), postedDate = instant(it.posted_date),
                expenseId = it.expense_id, description = it.description, notes = it.notes,
                createdAt = Iso.parseInstant(it.created_at), archivedAt = instant(it.archived_at),
                entries = entries[it.id].orEmpty(), categoryLabels = labels[it.id].orEmpty(),
                allocations = allocations[it.id].orEmpty().sortedBy { s -> s.categoryId },
                conversion = conversions[it.id], attachmentIds = txAttachments[it.id].orEmpty(),
            )
        }
        val links = ledger.allRelationships().executeAsList().map {
            Link(it.id, it.source_transaction_id, it.target_transaction_id, RelationshipType.valueOf(it.type), it.description, Iso.parseInstant(it.created_at))
        }
        val valuations = ledger.allValuations().executeAsList().map {
            Valuation(it.transaction_id, it.budget_currency, ValuationStatus.valueOf(it.status), it.equivalent_minor)
        }
        val budgets = planning.allBudgets().executeAsList().map {
            Budget(
                it.id, it.name, it.amount_minor, it.currency, it.category_id, it.time_zone, BudgetPeriod.valueOf(it.period),
                Iso.parseDate(it.start_date), it.end_date?.let(Iso::parseDate), it.is_active == 1L, instant(it.archived_at),
            )
        }
        val recurring = planning.allRecurring().executeAsList().map {
            RecurringExpense(
                id = it.id, expenseId = it.expense_id, expectedAmountMinor = it.expected_amount_minor, currency = it.currency,
                frequency = ExpenseFrequency.valueOf(it.frequency), customIntervalDays = it.custom_interval_days?.toInt(),
                startDate = Iso.parseDate(it.start_date), endDate = it.end_date?.let(Iso::parseDate),
                nextDueDate = Iso.parseDate(it.next_due_date), sourceId = it.payment_source_id,
                autoRenewal = it.auto_renewal?.let { v -> v == 1L }, status = RecurringExpenseStatus.valueOf(it.status),
                reminderDaysBefore = it.reminder_days_before?.toInt(),
            )
        }
        val snapshots = accounts.allSnapshots().executeAsList().map {
            BalanceSnapshot(it.id, it.payment_source_id, it.balance_minor, it.currency, Iso.parseInstant(it.snapshot_date), it.description)
        }
        val attachments = library.allAttachments().executeAsList().map {
            AttachmentRecord(
                it.id, it.file_name, it.local_path, it.mime_type, AttachmentType.valueOf(it.type), it.size_bytes,
                it.checksum, it.thumbnail_path, it.description, Iso.parseInstant(it.created_at),
            )
        }
        val audit = library.allAudit().executeAsList().map {
            AuditEntry(it.id, it.entity_type, it.entity_id, AuditAction.valueOf(it.action), it.previous_data, it.new_data, it.description, Iso.parseInstant(it.created_at))
        }
        return LedgerSnapshot(
            sources, balances, methods, categories, platforms, items, expenses, events, links, valuations,
            budgets, recurring, snapshots, attachments, owners, audit,
            settings = db.syncQueries.allSettings().executeAsList().associate { it.key to it.value_ },
        )
    }
}
