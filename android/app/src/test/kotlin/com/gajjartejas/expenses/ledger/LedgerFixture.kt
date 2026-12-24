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
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.assertEquals

val IST: ZoneId = ZoneId.of("Asia/Kolkata")

fun ist(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Instant =
    LocalDateTime.of(year, month, day, hour, minute).atZone(IST).toInstant()

fun uuid() = UUID.randomUUID().toString()

val NEED = Classification(ExpenseFrequency.ONE_TIME, ExpensePredictability.PLANNED, ExpenseNecessity.IMPORTANT)
val WANT = Classification(ExpenseFrequency.ONE_TIME, ExpensePredictability.UNPLANNED, ExpenseNecessity.OPTIONAL)

val LedgerSnapshot.balances: Map<String, Long> get() = sources.associate { it.id to balanceOf(it.id) }
val LedgerSnapshot.links get() = events.flatMap { linksFrom[it.id].orEmpty() }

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

    private val loader = LedgerSnapshotLoader(db, driver)
    private var last: LedgerSnapshot? = null

    /** The ledger as the app keeps it. Every test also checks that reading only what changed equals reading everything. */
    fun snapshot(): LedgerSnapshot {
        val next = last?.let(loader::update) ?: loader.load()
        assertSameLedger(LedgerSnapshotLoader(db, driver).load(), next)
        assertEquals(TestLedger.strings(driver, "SELECT payment_source_id, CAST(balance_minor AS INTEGER) FROM account_balance", 2).associate { (id, balance) -> id to balance!!.toLong() }, next.balances)
        return next.also { last = it }
    }

    private fun assertSameLedger(whole: LedgerSnapshot, updated: LedgerSnapshot) {
        assertEquals(whole.events, updated.events)
        assertEquals(whole.expenses.associateBy { it.id }, updated.expenses.associateBy { it.id })
        assertEquals(whole.links.toSet(), updated.links.toSet())
        for (event in whole.events) {
            assertEquals(event, updated.eventById[event.id])
            assertEquals(whole.linksTo[event.id]?.toSet(), updated.linksTo[event.id]?.toSet())
        }
        for (expense in whole.expenses) {
            assertEquals(expense, updated.expenseById[expense.id])
            assertEquals(whole.eventsByExpense[expense.id], updated.eventsByExpense[expense.id])
        }
        fun few(s: LedgerSnapshot) = listOf(s.sources, s.methods, s.categories, s.platforms, s.items, s.budgets, s.recurring, s.snapshots, s.attachments, s.sourceAttachments, s.settings, s.seq)
        assertEquals(few(whole), few(updated))
    }

    fun engine(currency: String = "INR") = SpendingEngine(snapshot(), ReportContext(currency, IST))

    /** Adds the made-up ledger of shared/large-ledger.sql. */
    fun fill(purchases: Int) {
        val script = File(TestLedger.migrationsDir, "../shared/large-ledger.sql").readText().replace("PURCHASES", purchases.toString())
        val statements = script.lines().filterNot { it.startsWith("--") }.joinToString("\n").split(Regex(";\\s*\n")).filter(String::isNotBlank)
        db.transaction { statements.forEach { driver.execute(null, it, 0) } }
    }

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
