package com.gajjartejas.expenses.core.db

import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.ledger.CategoryDraft
import com.gajjartejas.expenses.ledger.LedgerFixture
import com.gajjartejas.expenses.ledger.LedgerSeed
import com.gajjartejas.expenses.ledger.SharedSetting
import com.gajjartejas.expenses.ledger.ist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The triggers in 003_sync.sql must notice every change the writers make, or it would never reach another device. */
class SyncJournalTest {
    private fun LedgerFixture.changes() = db.syncQueries.allChanges().executeAsList()
    private fun LedgerFixture.changedBy(action: () -> Unit): Set<Pair<String, String>> {
        val before = changes().maxOfOrNull { it.seq } ?: 0
        action()
        return changes().filter { it.seq > before }.map { it.kind to it.record_id }.toSet()
    }

    @Test
    fun aPurchaseReportsEachRecordOnce() {
        LedgerFixture().run {
            val card = card()
            lateinit var p: LedgerFixture.Purchase
            val changed = changedBy { p = purchase(card, 79_900, ist(2026, 10, 22), lines = listOf(item("Mouse", 79_900))) }
            assertTrue(changed.containsAll(listOf("expense" to p.expenseId, "transaction" to p.transactionId)))
            assertEquals(setOf("expense", "transaction", "item", "platform", "audit"), changed.map { it.first }.toSet())
            assertEquals(changes().size, changes().map { it.kind to it.record_id }.toSet().size)
        }
    }

    @Test
    fun aChangeToAPartMarksItsRecord() {
        LedgerFixture().run {
            val p = purchase(card(), 100_000, ist(2026, 10, 2), categories = listOf(LedgerSeed.GROCERIES))
            val split = changedBy { writer.splitCategories(p.transactionId, listOf(LedgerSeed.GROCERIES to 70_000L, LedgerSeed.HOUSEHOLD to 30_000L)) }
            assertTrue(split.containsAll(listOf("transaction" to p.transactionId, "expense" to p.expenseId)))
            val valued = changedBy { writer.saveEquivalent(p.transactionId, "USD", 1_200) }
            assertTrue("transaction" to p.transactionId in valued)
        }
    }

    @Test
    fun removingALinkLeavesATombstone() {
        LedgerFixture().run {
            val card = card()
            val p = purchase(card, 100_000, ist(2026, 10, 2))
            val reward = cashback(card, 500, ist(2026, 10, 3), p.transactionId)
            val link = snapshot().linksFrom.getValue(reward).single().id
            writer.unlinkCashback(reward)
            assertEquals(1L, changes().single { it.kind == "relationship" && it.record_id == link }.deleted)
        }
    }

    @Test
    fun incomingChangesAreNotReportedAsLocalOnes() {
        LedgerFixture().run {
            db.syncQueries.setState("applying", "1")
            assertTrue(changedBy { card() }.isEmpty())
            db.syncQueries.setState("applying", "0")
            assertTrue(changedBy { card("Second") }.isNotEmpty())
        }
    }

    @Test
    fun untouchedDefaultsNeverWinButEditedOnesDo() {
        LedgerFixture().run {
            fun time(kind: String, id: String) = changes().single { it.kind == kind && it.record_id == id }.changed_at
            assertEquals(LedgerSeed.OLDEST, time("category", LedgerSeed.FOOD))
            assertEquals(LedgerSeed.OLDEST, time("payment_method", LedgerSeed.UNKNOWN_METHOD_ID))
            assertEquals(LedgerSeed.OLDEST, time("setting", SharedSetting.CURRENCY))
            now = ist(2026, 11, 1)
            writer.records.saveCategory(CategoryDraft(LedgerSeed.FOOD, "Meals", CategoryType.EXPENSE))
            writer.records.saveSetting(SharedSetting.CURRENCY, "USD")
            writer.records.ensureDefaults() // runs at every start
            assertTrue(time("category", LedgerSeed.FOOD) > "2026")
            assertTrue(time("setting", SharedSetting.CURRENCY) > "2026")
            assertEquals("USD", snapshot().reportingCurrency)
        }
    }

    @Test
    fun upgradingAnExistingLedgerListsEverythingAndKeepsTotals() {
        // Build a version 2 ledger holding the example data, then upgrade it.
        val source = LedgerFixture().apply { ExampleLedger.loadInto(writer) }
        val upgraded = TestLedger.newDriver()
        (1..2).forEach { TestLedger.applyVerbatim(upgraded, TestLedger.script(it)) }
        val tables = TestLedger.strings(upgraded, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'").map { it[0]!! }
        upgraded.execute(null, "PRAGMA foreign_keys = OFF", 0)
        tables.forEach { table ->
            val columns = TestLedger.strings(upgraded, "SELECT name FROM pragma_table_info('$table')").map { it[0]!! } // Without those added since.
            TestLedger.strings(source.driver, "SELECT ${columns.joinToString { "quote($it)" }} FROM $table", columns.size)
                .forEach { row -> upgraded.execute(null, "INSERT INTO $table(${columns.joinToString()}) VALUES (${row.joinToString()})", 0) }
        }
        upgraded.execute(null, "PRAGMA foreign_keys = ON", 0)
        val balances = "SELECT payment_source_id, balance_minor FROM account_balance ORDER BY 1"
        val before = TestLedger.strings(upgraded, balances, 2)
        (3..LedgerMigrations.LATEST_VERSION).forEach { TestLedger.applyVerbatim(upgraded, TestLedger.script(it)) }
        assertEquals(before, TestLedger.strings(upgraded, balances, 2))
        assertTrue(TestLedger.strings(upgraded, "PRAGMA foreign_key_check").isEmpty())
        mapOf("expense" to "expense", "transaction" to "financial_transaction", "relationship" to "transaction_relationship", "audit" to "audit_log", "category" to "category")
            .forEach { (kind, table) ->
                assertEquals(kind, TestLedger.scalarLong(upgraded, "SELECT COUNT(*) FROM $table"), TestLedger.scalarLong(upgraded, "SELECT COUNT(*) FROM sync_change WHERE kind = '$kind'"))
            }
    }

}
