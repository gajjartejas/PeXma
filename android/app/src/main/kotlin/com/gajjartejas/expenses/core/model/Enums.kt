package com.gajjartejas.expenses.core.model

/*
 * Kotlin forms of the enums in Requirement.md. Each `name` is the exact value stored in SQLite.
 * `label` is the user-facing text.
 */

enum class ExpenseFrequency(val label: String) {
    ONE_TIME("One time"), DAILY("Daily"), WEEKLY("Weekly"), MONTHLY("Monthly"),
    QUARTERLY("Quarterly"), HALF_YEARLY("Half-yearly"), YEARLY("Yearly"), CUSTOM("Custom"),
}

enum class ExpensePredictability(val label: String) {
    PLANNED("Planned"), UNPLANNED("Unplanned"), EMERGENCY("Emergency"),
}

enum class ExpenseNecessity(val label: String) {
    ESSENTIAL("Essential"), IMPORTANT("Important"), OPTIONAL("Optional"), AVOIDABLE("Avoidable");

    val isNeed: Boolean get() = this == ESSENTIAL || this == IMPORTANT
}

data class Classification(
    val frequency: ExpenseFrequency,
    val predictability: ExpensePredictability,
    val necessity: ExpenseNecessity,
)

enum class AttachmentType(val label: String) {
    IMAGE("Image"), PDF("PDF"), DOCUMENT("Document"), SPREADSHEET("Spreadsheet"), OTHER("Other");

    companion object {
        fun fromMime(mime: String): AttachmentType = when {
            mime.startsWith("image/") -> IMAGE
            mime == "application/pdf" -> PDF
            mime.contains("spreadsheet") || mime.contains("excel") || mime == "text/csv" -> SPREADSHEET
            mime.startsWith("text/") || mime.contains("word") || mime.contains("document") -> DOCUMENT
            else -> OTHER
        }
    }
}

/** What a document is, as opposed to the type of its file. Matches DOCUMENT_TAG in web/src/db/model.ts. */
enum class DocumentTag(val label: String) {
    PRODUCT("Product photo"), BILL("Bill or receipt"), INVOICE("Invoice"), PRODUCT_PAGE("Product page"),
    ORDER("Order confirmation"), PAYMENT("Payment proof"), WARRANTY("Warranty"), MANUAL("Manual"),
    RETURN("Return or refund"), STATEMENT("Statement"), OTHER("Other document");

    companion object {
        /** Null when nobody has said, or for a tag that only a newer version knows. */
        fun of(stored: String?): DocumentTag? = entries.firstOrNull { it.name == stored }

        private val WORDS = listOf(
            "invoice" to INVOICE, "receipt|bill" to BILL, "statement" to STATEMENT, "warranty|guarantee" to WARRANTY,
            "manual|guide" to MANUAL, "return|refund" to RETURN, "order" to ORDER, "product" to PRODUCT_PAGE,
        ).map { (words, tag) -> Regex("(?<![a-z])($words)s?(?![a-z])") to tag }

        /** What the file's name suggests, to save a tap. */
        fun guess(fileName: String): DocumentTag? = WORDS.firstOrNull { (words, _) -> words.containsMatchIn(fileName.lowercase()) }?.second
    }
}

enum class PaymentSourceType(val label: String, val pluralLabel: String) {
    BANK_ACCOUNT("Bank account", "Bank accounts"),
    CREDIT_CARD("Credit card", "Credit cards"),
    CASH("Cash", "Cash"),
    DIGITAL_WALLET("Digital wallet", "Wallets"),
    INVESTMENT_ACCOUNT("Investment account", "Investments"),
    PPF("PPF", "PPF"),
    OTHER("Other", "Other");

    /** Credit cards track an amount owed; every other source holds funds. */
    val defaultBalanceKind: BalanceKind get() = if (this == CREDIT_CARD) BalanceKind.LIABILITY else BalanceKind.ASSET
}

enum class BalanceKind { ASSET, LIABILITY }

enum class PaymentSourceStatus(val label: String) { ACTIVE("Active"), INACTIVE("Inactive"), CLOSED("Closed") }

enum class PaymentMethodType(val label: String) {
    DEBIT_CARD("Debit card"), UPI("UPI"), BANK_TRANSFER("Bank transfer"),
    DIRECT_DEBIT("Direct debit"), OTHER("Other"), UNKNOWN("Unknown"),
}

enum class ItemCategoryType(val label: String) {
    DIGITAL("Digital"), PHYSICAL("Physical"), SERVICE("Service"), FINANCIAL("Financial"), OTHER("Other");

    val isVirtual: Boolean get() = this == DIGITAL || this == SERVICE || this == FINANCIAL
}

enum class MeasurementUnit(val label: String, val symbol: String) {
    GRAM("Gram", "g"), KILOGRAM("Kilogram", "kg"),
    MILLIMETER("Millimeter", "mm"), CENTIMETER("Centimeter", "cm"), METER("Meter", "m"),
    LITER("Liter", "L"), MILLILITER("Milliliter", "mL"),
    PIECE("Piece", "pc"), OTHER("Other", ""),
}

enum class CategoryType(val label: String) {
    EXPENSE("Expense"), INCOME("Income"), TRANSFER("Transfer"), INVESTMENT("Investment"), TAX("Tax"), OTHER("Other"),
}

enum class ExpenseStatus(val label: String) {
    PLANNED("Planned"), ACTIVE("Active"), COMPLETED("Completed"), CANCELLED("Cancelled"),
}

enum class TransactionType(val label: String) {
    PURCHASE("Purchase"), CASHBACK("Cashback"), TAX("Tax"), BANK_FEE("Bank fee"), FOREX_FEE("Forex fee"),
    REFUND("Refund"), REVERSAL("Reversal"), TRANSFER("Transfer"), PAYMENT("Card payment"),
    INTEREST("Interest"), ADJUSTMENT("Correction"), INVESTMENT("Investment"), WITHDRAWAL("Withdrawal"),
    DEPOSIT("Deposit"), OTHER("Other"),
}

enum class TransactionStatus(val label: String) {
    PENDING("Pending"), POSTED("Posted"), FAILED("Failed"), CANCELLED("Cancelled"),
}

enum class EntryDirection(val label: String) {
    DEBIT("Debit"), CREDIT("Credit");

    val opposite: EntryDirection get() = if (this == DEBIT) CREDIT else DEBIT
}

enum class RelationshipType(val label: String, val acyclic: Boolean) {
    RELATED_TO("Related to", false),
    TAX_ON("Tax on", true),
    FEE_FOR("Fee for", true),
    REFUND_OF("Refund of", true),
    CASHBACK_FOR("Cashback for", true),
    REVERSAL_OF("Reversal of", true),
    INSTALLMENT_OF("Installment of", true),
    SETTLEMENT_OF("Settlement of", true),
    ADJUSTMENT_OF("Correction of", true),
}

enum class RecurringExpenseStatus(val label: String) {
    ACTIVE("Active"), PAUSED("Paused"), COMPLETED("Completed"), CANCELLED("Cancelled"),
}

enum class BudgetPeriod(val label: String) {
    WEEKLY("Weekly"), MONTHLY("Monthly"), QUARTERLY("Quarterly"), YEARLY("Yearly"), CUSTOM("Custom"),
}

enum class AuditAction(val label: String) {
    CREATED("Created"), UPDATED("Updated"), ARCHIVED("Archived"), RESTORED("Restored"),
    RELATIONSHIP_CREATED("Link added"), RELATIONSHIP_REMOVED("Link removed"),
}

enum class ValuationStatus { PENDING, SAVED }

/** Entity names stored in audit_log.entity_type. */
object EntityType {
    const val EXPENSE = "Expense"
    const val TRANSACTION = "FinancialTransaction"
    const val PAYMENT_SOURCE = "PaymentSource"
    const val PAYMENT_METHOD = "PaymentMethod"
    const val CATEGORY = "ExpenseCategory"
    const val PLATFORM = "Platform"
    const val ITEM = "ExpenseItem"
    const val BUDGET = "Budget"
    const val RECURRING = "RecurringExpense"
    const val SNAPSHOT = "PaymentSourceBalanceSnapshot"
    const val RELATIONSHIP = "TransactionRelationship"
    const val ATTACHMENT = "Attachment"
}

inline fun <reified E : Enum<E>> enumOrNull(value: String?): E? =
    value?.let { v -> enumValues<E>().firstOrNull { it.name == v } }
