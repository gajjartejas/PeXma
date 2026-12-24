package com.gajjartejas.expenses.core.db

import com.gajjartejas.expenses.TestLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationTest {
    private val now = "2026-10-01T00:00:00.000Z"

    @Test
    fun freshInstallReachesTheLatestVersion() {
        val driver = TestLedger.newDriver()
        assertEquals(0, TestLedger.userVersion(driver))
        TestLedger.migrate(driver)
        assertEquals(LedgerMigrations.LATEST_VERSION, TestLedger.userVersion(driver))
        val tables = TestLedger.strings(driver, "SELECT name FROM sqlite_master WHERE type = 'table'").map { it[0] }
        assertTrue(tables.containsAll(listOf("payment_source", "financial_transaction", "item_category", "audit_log")))
        val columns = TestLedger.strings(driver, "SELECT name FROM pragma_table_info('expense')").map { it[0] }
        assertEquals("is_subscription", columns.last())
    }

    @Test
    fun versionOneUpgradeKeepsRecordsAndNormalizesCardSuffix() {
        val driver = TestLedger.newDriver()
        TestLedger.applyVerbatim(driver, TestLedger.script(1))
        assertEquals(1, TestLedger.userVersion(driver))
        driver.execute(
            null,
            """INSERT INTO payment_source(id, name, type, balance_kind, masked_number, currency, opening_balance_minor, status, created_at, updated_at)
               VALUES ('s1', 'Card', 'CREDIT_CARD', 'LIABILITY', 'XXXX XXXX XXXX 4321', 'INR', 0, 'ACTIVE', '$now', '$now'),
                      ('s2', 'Old card', 'CREDIT_CARD', 'LIABILITY', 'ending soon', 'INR', 0, 'ACTIVE', '$now', '$now')""",
            0,
        )
        TestLedger.migrate(driver)
        assertEquals(LedgerMigrations.LATEST_VERSION, TestLedger.userVersion(driver))
        val rows = TestLedger.strings(driver, "SELECT id, masked_number FROM payment_source ORDER BY id", 2)
        assertEquals(listOf(listOf("s1", "4321"), listOf("s2", null)), rows)
    }

    @Test
    fun cardSuffixTriggerAcceptsOnlyFourDigits() {
        val driver = TestLedger.newDriver()
        TestLedger.migrate(driver)
        fun insert(id: String, masked: String) = driver.execute(
            null,
            """INSERT INTO payment_source(id, name, type, balance_kind, masked_number, currency, opening_balance_minor, status, created_at, updated_at)
               VALUES ('$id', 'Card', 'CREDIT_CARD', 'LIABILITY', '$masked', 'INR', 0, 'ACTIVE', '$now', '$now')""",
            0,
        )
        insert("ok", "1234")
        assertThrows(Exception::class.java) { insert("long", "12345") }
        assertThrows(Exception::class.java) { insert("full", "4111111111111111") }
        assertThrows(Exception::class.java) { insert("letters", "12a4") }
    }

    @Test
    fun foreignKeysAreEnforced() {
        val driver = TestLedger.newDriver()
        TestLedger.migrate(driver)
        assertThrows(Exception::class.java) {
            driver.execute(
                null,
                """INSERT INTO account_entry(id, transaction_id, payment_source_id, direction, amount_minor, currency, created_at, updated_at)
                   VALUES ('e', 'missing', 'missing', 'DEBIT', 100, 'INR', '$now', '$now')""",
                0,
            )
        }
    }

    @Test
    fun failedMigrationRollsBackCompletely() {
        val driver = TestLedger.newDriver()
        val broken = TestLedger.script(1).replace("CREATE TABLE audit_log", "CREATE TABLE audit_log_broken (x) ; CREATE TABLE broken(")
        assertThrows(Exception::class.java) { TestLedger.applyVerbatim(driver, broken) }
        assertEquals(0, TestLedger.userVersion(driver))
        assertEquals(0L, TestLedger.scalarLong(driver, "SELECT COUNT(*) FROM sqlite_master"))
    }

    @Test
    fun helperPathMatchesVerbatimPath() {
        // The Android open helper runs only the body statements inside its own transaction.
        val helper = TestLedger.newDriver()
        helper.execute(null, "BEGIN IMMEDIATE", 0)
        (1..LedgerMigrations.LATEST_VERSION).forEach { v ->
            LedgerMigrations.bodyStatements(TestLedger.script(v)).forEach { helper.execute(null, it, 0) }
        }
        helper.execute(null, "PRAGMA user_version = ${LedgerMigrations.LATEST_VERSION}", 0)
        helper.execute(null, "COMMIT", 0)

        val verbatim = TestLedger.newDriver()
        TestLedger.migrate(verbatim)
        assertEquals(SchemaDescription.of(verbatim), SchemaDescription.of(helper))
    }
}
