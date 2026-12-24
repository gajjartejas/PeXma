package com.gajjartejas.expenses.ledger

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.model.Classification
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseNecessity
import com.gajjartejas.expenses.core.model.ExpensePredictability
import com.gajjartejas.expenses.core.model.ItemCategoryType
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.time.Clock
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.data.LedgerSnapshotLoader
import com.gajjartejas.expenses.db.LedgerDb
import com.gajjartejas.expenses.reporting.ReportContext
import com.gajjartejas.expenses.reporting.SpendingEngine
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

val IST: ZoneId = ZoneId.of("Asia/Kolkata")

fun ist(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Instant =
    LocalDateTime.of(year, month, day, hour, minute).atZone(IST).toInstant()

fun uuid() = UUID.randomUUID().toString()

val NEED = Classification(ExpenseFrequency.ONE_TIME, ExpensePredictability.PLANNED, ExpenseNecessity.IMPORTANT)
val WANT = Classification(ExpenseFrequency.ONE_TIME, ExpensePredictability.UNPLANNED, ExpenseNecessity.OPTIONAL)

/** A real SQLite ledger on the JVM with helpers for the reference scenarios in AGENTS.md. */
class LedgerFixture(url: String = JdbcSqliteDriver.IN_MEMORY) {
    val driver: JdbcSqliteDriver
    val db: LedgerDb
    var now: Instant = ist(2026, 10, 1)
    val writer: LedgerWriter

    init {
        val (d, database) = TestLedger.open(url)
        driver = d
        db = database
        writer = LedgerWriter(db, Clock { now }, IdGenerator.Uuid) { "INR" }
        writer.records.ensureDefaults()
    }

    fun snapshot(): LedgerSnapshot = LedgerSnapshotLoader(db).load()
    fun engine(currency: String = "INR") = SpendingEngine(snapshot(), ReportContext(currency, IST))

    fun card(name: String = "ICICI Amazon Pay", lastFour: String = "4321", opening: Long = 0): String =
        writer.records.saveSource(SourceDraft(uuid(), name, PaymentSourceType.CREDIT_CARD, "INR", opening, "ICICI Bank", lastFour, 20_000_000, 18, 5))

    fun bank(name: String = "HDFC Savings", opening: Long = 50_000_000, currency: String = "INR"): String =
        writer.records.saveSource(SourceDraft(uuid(), name, PaymentSourceType.BANK_ACCOUNT, currency, opening, "HDFC Bank"))

    fun wallet(name: String = "Amazon Pay balance", opening: Long = 0): String =
        writer.records.saveSource(SourceDraft(uuid(), name, PaymentSourceType.DIGITAL_WALLET, "INR", opening))

    fun method(name: String, type: PaymentMethodType): String = writer.records.saveMethod(MethodDraft(uuid(), name, type))

    fun item(name: String, price: Long, quantity: Double = 1.0): PurchaseLine {
        val id = uuid()
        return PurchaseLine(
            itemId = id,
            newItem = ItemDraft(id, name, "Logitech", ItemCategoryType.PHYSICAL, listOf(LedgerSeed.ELECTRONICS), NEED),
            quantity = quantity, unitPriceMinor = price,
        )
    }

    data class Purchase(val expenseId: String, val transactionId: String)

    fun purchase(
        sourceId: String,
        amount: Long,
        at: Instant,
        title: String = "Amazon order",
        lines: List<PurchaseLine> = emptyList(),
        categories: List<String> = listOf(LedgerSeed.SHOPPING),
        allocations: List<Pair<String, Long>>? = null,
        methodId: String? = null,
        currency: String = "INR",
        billed: Long? = null,
        classification: Classification? = NEED,
        subscription: Boolean? = null,
        pending: Boolean = false,
        platform: String? = "Amazon",
    ): Purchase {
        val p = Purchase(uuid(), uuid())
        writer.postPurchase(
            PurchaseDraft(
                expenseId = p.expenseId, transactionId = p.transactionId, entryId = uuid(), title = title,
                date = at.atZone(IST).toLocalDate(), amountMinor = amount, currency = currency,
                posting = if (pending) Posting.pending(at) else Posting.posted(at), sourceId = sourceId, methodId = methodId,
                billedAmountMinor = billed, newPlatform = platform?.let { NewPlatform(uuid(), it) }, categoryIds = categories,
                allocations = allocations, classification = classification, isSubscription = subscription, lines = lines,
            ),
        )
        return p
    }

    fun cashback(sourceId: String, amount: Long, at: Instant, purchaseId: String?, pending: Boolean = false): String =
        writer.recordCashback(
            CashbackDraft(uuid(), uuid(), uuid(), amount, sourceId, if (pending) Posting.pending(at) else Posting.posted(at), purchaseId),
        )

    fun reversal(cashbackId: String, amount: Long, at: Instant): String =
        writer.reverseCashback(ReversalDraft(uuid(), uuid(), uuid(), cashbackId, amount, Posting.posted(at)))

    fun standalone(sourceId: String, type: com.gajjartejas.expenses.core.model.TransactionType, direction: EntryDirection, amount: Long, at: Instant): String =
        writer.recordStandalone(StandaloneDraft(uuid(), uuid(), type, sourceId, direction, amount, Posting.posted(at)))

    fun count(table: String): Long = TestLedger.scalarLong(driver, "SELECT COUNT(*) FROM $table")
}
