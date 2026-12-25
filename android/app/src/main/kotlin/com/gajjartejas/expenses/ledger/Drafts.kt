package com.gajjartejas.expenses.ledger

import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.BudgetPeriod
import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.core.model.Classification
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.DocumentTag
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseStatus
import com.gajjartejas.expenses.core.model.ItemCategoryType
import com.gajjartejas.expenses.core.model.MeasurementUnit
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.PaymentSourceStatus
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.RecordIcon
import com.gajjartejas.expenses.core.model.RecurringExpenseStatus
import com.gajjartejas.expenses.core.model.RelationshipType
import com.gajjartejas.expenses.core.model.TransactionStatus
import com.gajjartejas.expenses.core.model.TransactionType
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Thrown when a write breaks a ledger rule. The transaction is rolled back and the message is shown to the user. */
class LedgerError(message: String) : Exception(message)

fun interface IdGenerator {
    fun next(): String

    companion object {
        val Uuid = IdGenerator { UUID.randomUUID().toString() }
    }
}

/** When an event happened and, if posted, when the institution posted it. */
data class Posting(val status: TransactionStatus, val transactionInstant: Instant, val postedInstant: Instant?) {
    companion object {
        fun posted(at: Instant) = Posting(TransactionStatus.POSTED, at, at)
        fun pending(at: Instant) = Posting(TransactionStatus.PENDING, at, null)
    }
}

data class DraftAttachment(
    val id: String,
    val fileName: String,
    val localPath: String,
    val mimeType: String,
    val type: AttachmentType,
    val sizeBytes: Long,
    val checksum: String?,
    val thumbnailPath: String?,
    val description: String? = null,
    val tag: DocumentTag? = DocumentTag.guess(fileName),
)

/** An icon as a form leaves it. A new [picture] is stored with the record. */
data class IconDraft(val name: String? = null, val attachmentId: String? = null, val picture: DraftAttachment? = null) {
    constructor(icon: RecordIcon) : this(icon.name, icon.attachmentId)
}

data class NewPlatform(val id: String, val name: String, val website: String? = null)

data class ItemDraft(
    val id: String,
    val name: String,
    val company: String? = null,
    val category: ItemCategoryType,
    val catalogCategoryIds: List<String> = emptyList(),
    val classification: Classification,
    val quantity: Double = 1.0,
    val weight: Double? = null,
    val weightUnit: MeasurementUnit? = null,
    val size: Double? = null,
    val sizeUnit: MeasurementUnit? = null,
    val description: String? = null,
    val validUntil: LocalDate? = null,
    val attachments: List<DraftAttachment> = emptyList(),
    /** Null keeps the icon that the record has. The same goes for the drafts below. */
    val icon: IconDraft? = null,
)

data class PurchaseLine(
    val itemId: String,
    /** Set when the item is new and created together with the purchase. */
    val newItem: ItemDraft? = null,
    val quantity: Double,
    val unitPriceMinor: Long?,
    val discountMinor: Long? = null,
    val notes: String? = null,
)

data class PurchaseDraft(
    val expenseId: String,
    val transactionId: String,
    val entryId: String,
    val title: String,
    val date: LocalDate,
    val amountMinor: Long,
    val currency: String,
    val posting: Posting,
    val sourceId: String,
    val methodId: String? = null,
    /** Required when the account currency differs from the purchase currency: the amount actually billed. */
    val billedAmountMinor: Long? = null,
    val platformId: String? = null,
    val newPlatform: NewPlatform? = null,
    val description: String? = null,
    val categoryIds: List<String> = emptyList(),
    /** Explicit monetary split; by default the first category takes the whole amount. */
    val allocations: List<Pair<String, Long>>? = null,
    val classification: Classification? = null,
    val isSubscription: Boolean? = null,
    val lines: List<PurchaseLine> = emptyList(),
    val attachments: List<DraftAttachment> = emptyList(),
    val externalId: String? = null,
)

data class CashbackDraft(
    val transactionId: String,
    val entryId: String,
    val linkId: String,
    val amountMinor: Long,
    val sourceId: String,
    val posting: Posting,
    val purchaseId: String?,
    val methodId: String? = null,
    val description: String? = null,
)

data class ReversalDraft(
    val transactionId: String,
    val entryId: String,
    val linkId: String,
    val cashbackId: String,
    val amountMinor: Long,
    val posting: Posting,
    /** Defaults to the account that received the cashback. */
    val sourceId: String? = null,
    val description: String? = null,
)

data class RefundDraft(
    val transactionId: String,
    val entryId: String,
    val linkId: String,
    val purchaseId: String,
    val amountMinor: Long,
    val sourceId: String,
    val posting: Posting,
    val methodId: String? = null,
    val description: String? = null,
)

data class CorrectionDraft(
    val transactionId: String,
    val entryId: String,
    val linkId: String,
    val purchaseId: String,
    val correctedAmountMinor: Long,
    val reason: String,
    val postedInstant: Instant,
)

data class FeeDraft(val transactionId: String, val entryId: String, val linkId: String, val amountMinor: Long, val type: TransactionType = TransactionType.BANK_FEE)

data class TransferDraft(
    val transactionId: String,
    val debitEntryId: String,
    val creditEntryId: String,
    val fromSourceId: String,
    val toSourceId: String,
    val sentAmountMinor: Long,
    val receivedAmountMinor: Long,
    val posting: Posting,
    val methodId: String? = null,
    val description: String? = null,
    val fee: FeeDraft? = null,
)

data class CardPaymentDraft(
    val transactionId: String,
    val bankEntryId: String,
    val cardEntryId: String,
    val bankSourceId: String,
    val cardSourceId: String,
    val amountMinor: Long,
    val posting: Posting,
    val methodId: String? = null,
    val description: String? = null,
)

data class StandaloneDraft(
    val transactionId: String,
    val entryId: String,
    val type: TransactionType,
    val sourceId: String,
    val direction: EntryDirection,
    val amountMinor: Long,
    val posting: Posting,
    val methodId: String? = null,
    val categoryId: String? = null,
    val description: String? = null,
    val notes: String? = null,
)

data class LinkDraft(
    val linkId: String,
    val sourceId: String,
    val targetId: String,
    val type: RelationshipType,
    val description: String? = null,
)

data class SourceDraft(
    val id: String,
    val name: String,
    val type: PaymentSourceType,
    val currency: String,
    val openingBalanceMinor: Long,
    val institution: String? = null,
    val lastFour: String? = null,
    val creditLimitMinor: Long? = null,
    val billDay: Int? = null,
    val dueDay: Int? = null,
    val description: String? = null,
    val status: PaymentSourceStatus = PaymentSourceStatus.ACTIVE,
    val icon: IconDraft? = null,
)

data class MethodDraft(val id: String, val name: String, val type: PaymentMethodType, val icon: IconDraft? = null)

data class CategoryDraft(
    val id: String,
    val name: String,
    val type: CategoryType,
    val parentId: String? = null,
    val icon: IconDraft? = null,
    val color: String? = null,
    val description: String? = null,
)

data class PlatformDraft(val id: String, val name: String, val website: String? = null, val description: String? = null, val icon: IconDraft? = null)

data class ExpenseEdit(
    val expenseId: String,
    val title: String,
    val date: LocalDate,
    val platformId: String?,
    val newPlatform: NewPlatform? = null,
    val categoryIds: List<String>,
    val classification: Classification?,
    val isSubscription: Boolean?,
    val description: String?,
    val status: ExpenseStatus,
)

data class BudgetDraft(
    val id: String,
    val name: String,
    val amountMinor: Long,
    val currency: String,
    val categoryId: String?,
    val timeZone: String,
    val period: BudgetPeriod,
    val startDate: LocalDate,
    val endDate: LocalDate?,
    val isActive: Boolean = true,
)

data class RecurringDraft(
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
)

/** A schedule's template expense, created when the user names a new one. */
data class TemplateExpenseDraft(
    val id: String,
    val title: String,
    val platformId: String?,
    val categoryIds: List<String>,
    val classification: Classification?,
    val isSubscription: Boolean?,
)

data class SnapshotDraft(val id: String, val sourceId: String, val balanceMinor: Long, val snapshotInstant: Instant, val description: String?)
