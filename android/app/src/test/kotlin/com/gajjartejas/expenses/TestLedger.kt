package com.gajjartejas.expenses

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.gajjartejas.expenses.core.db.LedgerMigrations
import com.gajjartejas.expenses.core.db.SqlScriptSplitter
import com.gajjartejas.expenses.core.db.StatementKind
import com.gajjartejas.expenses.db.LedgerDb
import java.io.File
import java.util.Properties

/** Opens real SQLite databases on the JVM using the canonical migrations from database/. */
object TestLedger {
    val migrationsDir: File
        get() = File(System.getProperty("ledger.migrations.dir") ?: "../../database")

    fun script(version: Int): String = File(migrationsDir, LedgerMigrations.fileName(version)).readText()

    fun newDriver(url: String = JdbcSqliteDriver.IN_MEMORY): JdbcSqliteDriver =
        JdbcSqliteDriver(url, Properties().apply { put("foreign_keys", "true") })

    fun userVersion(driver: SqlDriver): Int = scalarLong(driver, "PRAGMA user_version").toInt()

    fun scalarLong(driver: SqlDriver, sql: String): Long = driver.executeQuery(null, sql, { cursor ->
        cursor.next()
        QueryResult.Value(cursor.getLong(0) ?: 0L)
    }, 0).value

    fun strings(driver: SqlDriver, sql: String, columns: Int = 1): List<List<String?>> = driver.executeQuery(null, sql, { cursor ->
        val rows = mutableListOf<List<String?>>()
        while (cursor.next().value) rows += (0 until columns).map { cursor.getString(it) }
        QueryResult.Value(rows)
    }, 0).value

    /** Runs a script exactly as written, including its own BEGIN IMMEDIATE / COMMIT. Rolls back on error. */
    fun applyVerbatim(driver: SqlDriver, script: String) {
        val statements = SqlScriptSplitter.split(script)
        var inTransaction = false
        try {
            for (statement in statements) {
                driver.execute(null, statement.sql, 0)
                if (statement.kind == StatementKind.TRANSACTION_CONTROL) {
                    inTransaction = statement.sql.uppercase().startsWith("BEGIN")
                }
            }
        } catch (e: Exception) {
            if (inTransaction) driver.execute(null, "ROLLBACK", 0)
            throw e
        }
    }

    /** database/README: version 0 runs 001 then 002, version 1 runs 002, version 2 opens directly. */
    fun migrate(driver: SqlDriver) {
        while (true) {
            val version = userVersion(driver)
            if (version >= LedgerMigrations.LATEST_VERSION) return
            applyVerbatim(driver, script(version + 1))
            check(userVersion(driver) == version + 1) { "Migration ${version + 1} did not set user_version" }
        }
    }

    fun open(url: String = JdbcSqliteDriver.IN_MEMORY): Pair<JdbcSqliteDriver, LedgerDb> {
        if (url != JdbcSqliteDriver.IN_MEMORY) migrateFile(url)
        val driver = newDriver(url)
        migrate(driver)
        return driver to LedgerDb(driver)
    }

    /**
     * SQLDelight's file-backed JDBC driver closes its connection between statements outside a transaction, so a
     * script's own BEGIN/COMMIT would be lost. Migrate files on one plain JDBC connection, as an app would.
     */
    private fun migrateFile(url: String) {
        java.sql.DriverManager.getConnection(url).use { connection ->
            connection.createStatement().use { it.execute("PRAGMA foreign_keys = ON") }
            fun version() = connection.createStatement().use { st -> st.executeQuery("PRAGMA user_version").use { it.next(); it.getInt(1) } }
            while (version() < LedgerMigrations.LATEST_VERSION) {
                val statements = SqlScriptSplitter.split(script(version() + 1))
                try {
                    statements.forEach { s -> connection.createStatement().use { it.execute(s.sql) } }
                } catch (e: Exception) {
                    runCatching { connection.createStatement().use { it.execute("ROLLBACK") } }
                    throw e
                }
            }
        }
    }
}
