package com.gajjartejas.expenses.ledger

import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.data.sync.SyncReplica
import java.io.File
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The demo ledger must reproduce the numbers quoted in AGENTS.md and SCREENS.md. */
class ExampleLedgerTest {
    @Test
    fun referenceNumbersMatchTheDesigns() {
        LedgerFixture().run {
            ExampleLedger.loadInto(writer)
            ExampleLedger.loadInto(writer) // loading twice changes nothing
            val e = engine()
            val october = DateRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31))
            val oct = e.total(october)
            assertEquals(139_300, oct.netMinor)
            assertEquals(139_800, oct.purchasesMinor)
            assertEquals(1, oct.incompleteCount) // the US$10 domain until its INR value is saved

            val amazon = e.expenseSummary(ExampleLedger.AMAZON_EXPENSE)!!
            assertEquals(139_800, amazon.paidMinor)
            assertEquals(500, amazon.cashbackMinor)
            assertEquals(139_300, amazon.netCostMinor)
            val card = e.snapshot.sources.single { it.name == "ICICI Amazon Pay" }
            assertEquals(139_300, e.snapshot.balanceOf(card.id))

            val november = e.byMethod(DateRange.monthOf(LocalDate.of(2026, 11, 1))).associate { it.methodName to it.netMinor }
            assertEquals(70_000L, november["HDFC debit card"])
            assertEquals(30_000L, november["Google Pay UPI"])

            val budget = e.snapshot.budgets.single()
            assertEquals(360_700, e.budgetStatus(budget, LocalDate.of(2026, 10, 24)).remainingMinor)

            val domain = e.pendingConversions().single()
            writer.saveEquivalent(domain.id, "INR", 85_000)
            assertEquals(224_300, engine().total(october).netMinor)
            assertTrue(!engine().total(october).isIncomplete)
            assertEquals(1, snapshot().recurring.size)
        }
    }

    /** Another phone renames the subscription while this one removes the example, so the renamed one comes back alone. */
    @Test
    fun aLeftoverIsRemovedBeforeLoadingAgain() {
        LedgerFixture().run {
            ExampleLedger.loadInto(writer)
            val template = snapshot().recurring.single().expenseId
            db.transaction {
                ExampleLedger.removeFrom(writer, replica())
                driver.execute(null, "INSERT INTO expense(id, title, date, status, created_at, updated_at) VALUES ('$template', 'Renamed', '2026-10-05', 'PLANNED', '2026-12-24T00:00:00.000Z', '2026-12-24T00:00:00.000Z')", 0)
            }
            assertTrue(ExampleLedger.isLoaded(snapshot()))
            val before = counts()
            assertThrows(LedgerError::class.java) { ExampleLedger.loadInto(writer) }
            assertEquals("nothing was half loaded", before, counts())
            ExampleLedger.removeFrom(writer, replica())
            assertFalse(ExampleLedger.isLoaded(snapshot()))
            ExampleLedger.loadInto(writer)
            assertEquals(5, snapshot().events.size)
        }
    }

    private fun LedgerFixture.replica() = SyncReplica(db, driver)
    private fun LedgerFixture.counts() = listOf("payment_source", "payment_method", "platform", "item", "expense", "financial_transaction", "account_entry", "budget", "recurring_expense", "transaction_relationship", "audit_log", "category")
        .associateWith { TestLedger.scalarLong(driver, "SELECT count(*) FROM $it") }

    @Test
    fun theExampleCanBeRemovedWithoutATrace() {
        LedgerFixture().run {
            val before = counts()
            ExampleLedger.loadInto(writer)
            assertTrue(ExampleLedger.isLoaded(snapshot()))
            assertEquals(emptyList<String>(), ExampleLedger.removeFrom(writer, replica()))
            assertEquals(before, counts())
            assertFalse(ExampleLedger.isLoaded(snapshot()))
            ExampleLedger.loadInto(writer)
            assertEquals(5, snapshot().events.size)
        }
    }

    @Test
    fun removingTheExampleKeepsYourOwnRecordsAndWhatTheyUse() {
        LedgerFixture().run {
            val own = bank("My bank")
            ExampleLedger.loadInto(writer)
            val data = snapshot()
            val hdfc = data.sources.first { it.name == "HDFC Savings" }.id
            val mine = purchase(hdfc, 12_300, ist(2026, 10, 30), title = "My own purchase", platform = "My shop")
            val mouse = data.items.first { it.name == "Wireless mouse" }.id
            driver.execute(null, "INSERT INTO expense_item(expense_id, item_id, quantity) VALUES ('${mine.expenseId}', '$mouse', 1.0)", 0)
            val reward = cashback(own, 900, ist(2026, 10, 31), ExampleLedger.AMAZON_PURCHASE)
            val total = engine().total(DateRange(LocalDate.of(2026, 10, 30), LocalDate.of(2026, 10, 31))).netMinor
            val kept = ExampleLedger.removeFrom(writer, replica())
            assertEquals(setOf("HDFC Savings", "Wireless mouse"), kept.toSet())
            val after = snapshot()
            assertEquals(setOf(mine.transactionId, reward), after.events.map { it.id }.toSet())
            assertEquals(setOf("My bank", "HDFC Savings"), after.sources.map { it.name }.toSet())
            assertEquals(4_987_700L, after.balances.getValue(hdfc))
            assertTrue(after.links.isEmpty())
            assertEquals(total, engine().total(DateRange(LocalDate.of(2026, 10, 30), LocalDate.of(2026, 10, 31))).netMinor)
            assertEquals(emptyList<List<String?>>(), TestLedger.strings(driver, "PRAGMA foreign_key_check"))

            // What stayed is in use, so there is nothing left to remove and the example can be loaded again.
            assertFalse(ExampleLedger.isLoaded(after))
            ExampleLedger.loadInto(writer)
            assertEquals(2 + 5, snapshot().events.size)
            assertEquals(4_987_700L - 100_000L, snapshot().balances.getValue(hdfc))
        }
    }

    @Test
    fun theListOfExampleRecordsIsCompleteAndSharedWithTheServer() {
        val shared = Json.parseToJsonElement(File(TestLedger.migrationsDir.absoluteFile.parentFile, "shared/example-ids.json").readText()).jsonObject
        assertEquals(shared.mapValues { (_, ids) -> ids.jsonArray.map { it.jsonPrimitive.content } }, ExampleLedger.RECORDS)
    }
}
