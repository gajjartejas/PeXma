package com.gajjartejas.expenses

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.gajjartejas.expenses.core.db.LedgerDatabaseOpener
import com.gajjartejas.expenses.core.db.LedgerMigrations
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Runs the canonical migrations through Android's own SQLite and open helper. */
class DeviceDatabaseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "migration-test.db"
    private val now = "2026-10-01T00:00:00.000Z"

    @After fun cleanUp() { context.deleteDatabase(name) }

    private fun SupportSQLiteDatabase.scalar(sql: String): String? = query(sql).use { if (it.moveToFirst()) it.getString(0) else null }

    @Test
    fun freshInstallCreatesTheLatestVersionWithForeignKeysOn() {
        LedgerDatabaseOpener.openHelper(context, name).use { helper ->
            val db = helper.writableDatabase
            assertEquals(LedgerMigrations.LATEST_VERSION, db.version)
            assertEquals("1", db.scalar("PRAGMA foreign_keys"))
            assertEquals("82", db.scalar("SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger'"))
            assertThrows(Exception::class.java) {
                db.execSQL("INSERT INTO account_entry VALUES ('e','missing','missing','DEBIT',100,'INR',NULL,'$now','$now')")
            }
        }
    }

    @Test
    fun versionOneUpgradesInPlaceAndKeepsRecords() {
        val path = context.getDatabasePath(name).apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(path, null).use { v1 ->
            val script = context.assets.open("migrations/${LedgerMigrations.fileName(1)}").bufferedReader().readText()
            LedgerMigrations.bodyStatements(script).forEach(v1::execSQL)
            v1.execSQL(
                """INSERT INTO payment_source(id, name, type, balance_kind, masked_number, currency, opening_balance_minor, status, created_at, updated_at)
                   VALUES ('s1','Card','CREDIT_CARD','LIABILITY','XXXX XXXX XXXX 4321','INR',12345,'ACTIVE','$now','$now')""",
            )
            v1.version = 1
        }
        LedgerDatabaseOpener.openHelper(context, name).use { helper ->
            val db = helper.writableDatabase
            assertEquals(LedgerMigrations.LATEST_VERSION, db.version)
            assertEquals("4321", db.scalar("SELECT masked_number FROM payment_source WHERE id = 's1'"))
            assertEquals("12345", db.scalar("SELECT balance_minor FROM account_balance WHERE payment_source_id = 's1'"))
            assertEquals("The first sync must send it", "1", db.scalar("SELECT COUNT(*) FROM sync_change WHERE kind = 'payment_source' AND record_id = 's1'"))
        }
    }
}
