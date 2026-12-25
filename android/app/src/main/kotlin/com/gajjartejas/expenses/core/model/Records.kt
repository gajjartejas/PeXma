package com.gajjartejas.expenses.core.model

import com.gajjartejas.expenses.core.money.LineMath
import com.gajjartejas.expenses.core.money.Money
import java.time.Instant
import java.time.LocalDate

/**
 * A small picture for a record: the user's own one, or else [name], which is one of the app's icons or an emoji. Both are
 * null when nobody chose anything.
 */
data class RecordIcon(val name: String? = null, val attachmentId: String? = null) {
    val isEmpty get() = name == null && attachmentId == null

    companion object {
        val NONE = RecordIcon()
    }
}

data class PaymentSource(
    val id: String,
    val name: String,
    val type: PaymentSourceType,
    val balanceKind: BalanceKind,
    val institution: String?,
    val maskedNumber: String?,
    val currency: String,
    val openingBalanceMinor: Long,
    val creditLimitMinor: Long?,
    val billDay: Int?,
    val dueDay: Int?,
    val description: String?,
    val status: PaymentSourceStatus,
    val icon: RecordIcon,
    val createdAt: Instant,
    val archivedAt: Instant?,
) {
    val isArchived get() = archivedAt != null
    val isLiability get() = balanceKind == BalanceKind.LIABILITY
    val isUsable get() = !isArchived && status != PaymentSourceStatus.CLOSED

    /** “Amount owed” for liabilities such as credit cards; “Balance” for funds held. */
    val balanceLabel get() = if (isLiability) "Amount owed" else "Balance"

    /** Bank-funded payments must name the payment method on the entry. */
    val needsPaymentMethod get() = type == PaymentSourceType.BANK_ACCOUNT

    /**
     * For showing only. Android never starts a line with a middle dot, so a long name would split the digits instead.
     * The invisible U+200C in front of the dots lets them move to the next line together.
     */
    val displayName: String get() = if (maskedNumber.isNullOrBlank()) name else "$name \u200C··\u00A0$maskedNumber"
}

data class PaymentMethod(
    val id: String,
    val name: String,
    val type: PaymentMethodType,
    val icon: RecordIcon,
    val archivedAt: Instant?,
) {
    val isArchived get() = archivedAt != null
}

data class Category(
    val id: String,
    val name: String,
    val parentId: String?,
    val type: CategoryType,
    val icon: RecordIcon,
    val color: String?,
    val description: String?,
    val archivedAt: Instant?,
) {
    val isArchived get() = archivedAt != null
}

data class Platform(
    val id: String,
    val name: String,
    val website: String?,
    val icon: RecordIcon,
    val description: String?,
    val archivedAt: Instant?,
) {
    val isArchived get() = archivedAt != null
}

data class Item(
    val id: String,
    val name: String,
    val company: String?,
    val category: ItemCategoryType,
    val quantity: Double,
    val weight: Double?,
    val weightUnit: MeasurementUnit?,
    val size: Double?,
    val sizeUnit: MeasurementUnit?,
    val isVirtual: Boolean,
    val classification: Classification,
    val description: String?,
    val validUntil: LocalDate?,
    /** Without one, the first photo stands for the item. */
    val icon: RecordIcon,
    val archivedAt: Instant?,
    val catalogCategoryIds: List<String>,
    val attachmentIds: List<String>,
) {
    val isArchived get() = archivedAt != null
}

data class ExpenseLine(
    val itemId: String,
    val quantity: Double,
    val unitPriceMinor: Long?,
    val currency: String?,
    val discountMinor: Long?,
    val notes: String?,
) {
    val lineTotalMinor: Long? get() = LineMath.lineTotal(quantity, unitPriceMinor, discountMinor)
}

data class Expense(
    val id: String,
    val title: String,
    val date: LocalDate,
    val platformId: String?,
    val classification: Classification?,
    val description: String?,
    val status: ExpenseStatus,
    val isSubscription: Boolean?,
    val archivedAt: Instant?,
    val categoryIds: List<String>,
    val lines: List<ExpenseLine>,
    val attachmentIds: List<String>,
) {
    val isArchived get() = archivedAt != null
}

data class Entry(
    val sourceId: String,
    val direction: EntryDirection,
    val amountMinor: Long,
    val currency: String,
    val methodId: String?,
) {
    val money get() = Money(amountMinor, currency)
}

data class CategoryShare(val categoryId: String, val currency: String, val amountMinor: Long)

data class Conversion(
    val originalAmountMinor: Long,
    val originalCurrency: String,
    val convertedAmountMinor: Long,
    val convertedCurrency: String,
    val exchangeRate: String,
    val conversionDate: Instant?,
    val source: String?,
)

/** A financial transaction with its account entries and category data. */
data class LedgerEvent(
    val id: String,
    val externalId: String?,
    val type: TransactionType,
    val status: TransactionStatus,
    val amountMinor: Long,
    val currency: String,
    val transactionDate: Instant,
    val postedDate: Instant?,
    val expenseId: String?,
    val description: String?,
    val notes: String?,
    val createdAt: Instant,
    val archivedAt: Instant?,
    val entries: List<Entry>,
    val categoryLabels: List<String>,
    val allocations: List<CategoryShare>,
    val conversion: Conversion?,
    val valuations: List<Valuation>,
    val attachmentIds: List<String>,
) {
    val money get() = Money(amountMinor, currency)
    val isPosted get() = status == TransactionStatus.POSTED

    /** Posted or still pending, but not failed or cancelled. */
    val isLive get() = isPosted || status == TransactionStatus.PENDING
    val isArchived get() = archivedAt != null

    /** The date used for periods: posting date when posted, otherwise the transaction date. */
    val effectiveInstant: Instant get() = postedDate ?: transactionDate

    /** Statement direction of a single-sided event (purchase debit, cashback credit). Null for two-sided transfers. */
    val direction: EntryDirection?
        get() = entries.firstOrNull()?.direction?.takeIf { first -> entries.all { it.direction == first } }
}

data class Link(
    val id: String,
    val sourceId: String,
    val targetId: String,
    val type: RelationshipType,
    val description: String?,
)

data class Valuation(
    val currency: String,
    val status: ValuationStatus,
    val equivalentMinor: Long?,
)

data class Budget(
    val id: String,
    val name: String,
    val amountMinor: Long,
    val currency: String,
    val categoryId: String?,
    val timeZone: String,
    val period: BudgetPeriod,
    val startDate: LocalDate,
    val endDate: LocalDate?,
    val isActive: Boolean,
    val archivedAt: Instant?,
) {
    val limit get() = Money(amountMinor, currency)
    val isArchived get() = archivedAt != null
}

data class RecurringExpense(
    val id: String,
    val expenseId: String,
    val expectedAmountMinor: Long,
    val currency: String,
    val frequency: ExpenseFrequency,
    val customIntervalDays: Int?,
    val startDate: LocalDate,
    val endDate: LocalDate?,
    val nextDueDate: LocalDate,
    val sourceId: String?,
    val autoRenewal: Boolean?,
    val status: RecurringExpenseStatus,
    val reminderDaysBefore: Int?,
) {
    val expected get() = Money(expectedAmountMinor, currency)
}

data class BalanceSnapshot(
    val id: String,
    val sourceId: String,
    val balanceMinor: Long,
    val currency: String,
    val snapshotDate: Instant,
    val description: String?,
)

data class AttachmentRecord(
    val id: String,
    val fileName: String,
    val localPath: String,
    val mimeType: String,
    val type: AttachmentType,
    val sizeBytes: Long,
    val checksum: String?,
    val thumbnailPath: String?,
    val description: String?,
    val createdAt: Instant,
    val tag: DocumentTag? = null,
) {
    /** What it is, or else the type of the file. */
    val label: String get() = tag?.label ?: type.label
}

data class AuditEntry(
    val id: String,
    val entityType: String,
    val entityId: String,
    val action: AuditAction,
    val previousData: String?,
    val newData: String?,
    val description: String?,
    val createdAt: Instant,
)

/** Which record an attachment belongs to. */
data class AttachmentOwner(val kind: Kind, val id: String) {
    enum class Kind { EXPENSE, ITEM, TRANSACTION, SOURCE }
}
