package com.gajjartejas.expenses.data

import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.ledger.LedgerFixture
import com.gajjartejas.expenses.ledger.ist
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The ledger from shared/large-ledger.sql, which the web app's tests use too. */
class LargeLedgerTest {
    /** More purchases than one step of the loader reads, so the steps have to join up. */
    @Test
    fun everyPurchaseIsReadAndTotalled() = LedgerFixture().run {
        fill(9_000)
        val engine = engine()
        assertEquals(9_000, engine.snapshot.expenses.size)
        assertEquals(9_900, engine.snapshot.events.size)
        assertEquals(engine.snapshot.events.sortedWith(LedgerRecords.NEWEST_FIRST), engine.snapshot.events)

        fun sum(where: String) = TestLedger.scalarLong(
            driver, "SELECT sum(coalesce(v.equivalent_minor, t.amount_minor)) FROM financial_transaction t LEFT JOIN budget_valuation v ON v.transaction_id = t.id WHERE $where",
        )
        val all = engine.total(DateRange(LocalDate.of(2016, 12, 31), LocalDate.of(2027, 1, 1)))
        // Cashback in dollars has no value in rupees.
        assertEquals(sum("t.type = 'PURCHASE'"), all.purchasesMinor)
        assertEquals(sum("t.type = 'CASHBACK' AND t.currency = 'INR'"), all.creditsMinor)

        val march = DateRange(LocalDate.of(2020, 3, 1), LocalDate.of(2020, 3, 31))
        val inMarch = "t.posted_date >= '${march.startIso(engine.context.zone)}' AND t.posted_date < '${march.endExclusiveIso(engine.context.zone)}'"
        assertEquals(sum("t.type = 'PURCHASE' AND $inMarch"), engine.total(march).purchasesMinor)
        assertEquals(engine.sizeOf(march), engine.eventsIn(march, includeHidden = true).size)
        assertEquals(listOf("Merchant 72 order 4000"), engine.search("order 4000").map { engine.row(it).title }.distinct())
    }

    @Test
    fun oneChangeAmongManyIsAllThatIsReadAgain() = LedgerFixture().run {
        fill(5_000)
        val before = snapshot()
        val target = before.events.first { it.type == TransactionType.PURCHASE }
        writer.records.setExpenseArchived(target.expenseId!!, true)
        val account = before.sources.first().id
        purchase(account, 12_300, ist(2020, 5, 5), "In the middle")
        val after = snapshot() // Compared with a full read.
        assertEquals(before.events.size + 1, after.events.size)
        assertEquals(true, after.expenseById.getValue(target.expenseId!!).isArchived)
        // Everything else is the same object, not a new copy.
        assertEquals(before.events.size - 0, after.events.count { event -> before.eventById[event.id] === event })
    }

    @Test
    fun theHistoryIsReadInParts() = LedgerFixture().run {
        fill(500)
        val card = card()
        val shoes = purchase(card, 200_000, ist(2026, 12, 25), "Shoes")
        cashback(card, 500, ist(2026, 12, 25), shoes.transactionId)
        val log = AuditLog(driver)
        runBlocking {
            val counts = log.counts()
            assertEquals(501, counts["Expense"])
            // The link was recorded on both transactions and counts once: 502 payments and 1 link.
            assertEquals(503, counts["FinancialTransaction"])
            val newest = log.newest(null, 40)
            assertEquals(40, newest.size)
            assertEquals(newest.sortedByDescending { it.createdAt }.map { it.createdAt }, newest.map { it.createdAt })
            assertEquals(10, log.newest("Expense", 10).count { it.entityType == "Expense" })
            assertEquals(3, log.about(listOf("Expense" to shoes.expenseId, "FinancialTransaction" to shoes.transactionId)).size)
            assertEquals(2, log.countAbout("FinancialTransaction", shoes.transactionId))
        }
    }

    @Test
    fun storedTimesAreReadExactly() {
        for (text in listOf("1970-01-01T00:00:00.000Z", "2024-02-29T23:59:59.999Z", "2026-12-24T04:45:00.007Z", "2000-12-31T12:00:00.100Z", "2026-12-24T04:45:00Z")) assertEquals(Instant.parse(text), Iso.parseInstant(text))
        for (text in listOf("2026-02-29T00:00:00.000Z", "2026-13-01T00:00:00.000Z", "2026-12-24T24:61:00.000Z", "2026-1a-24T04:45:00.000Z", "")) assertThrows(text, Exception::class.java) { Iso.parseInstant(text) }
    }
}
