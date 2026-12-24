package com.gajjartejas.expenses.core.db

import app.cash.sqldelight.db.SqlDriver
import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.db.LedgerDb
import org.junit.Assert.assertEquals
import org.junit.Test

/** Describes a schema through SQLite's own catalog so two databases can be compared. */
data class SchemaDescription(
    val tables: Map<String, TableDescription>,
    val indexes: Map<String, String>,
    val views: Map<String, String>,
    val triggers: Set<String>,
) {
    data class TableDescription(
        val columns: List<List<String?>>,
        val foreignKeys: List<List<String?>>,
        val definitions: List<String>,
    )

    companion object {
        fun of(driver: SqlDriver): SchemaDescription {
            val objects = TestLedger.strings(driver, "SELECT type, name, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'", 3)
            val tables = objects.filter { it[0] == "table" }.associate { (_, name, sql) ->
                name!! to TableDescription(
                    columns = TestLedger.strings(driver, "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info('$name') ORDER BY name", 5),
                    foreignKeys = TestLedger.strings(
                        driver,
                        "SELECT \"table\", \"from\", \"to\" FROM pragma_foreign_key_list('$name') ORDER BY \"table\", \"from\"",
                        3,
                    ),
                    definitions = topLevelDefinitions(sql!!),
                )
            }
            val indexes = objects.filter { it[0] == "index" }.associate { it[1]!! to normalize(it[2] ?: "") }
            val views = objects.filter { it[0] == "view" }.associate { it[1]!! to normalize(it[2]!!) }
            val triggers = objects.filter { it[0] == "trigger" }.map { it[1]!! }.toSet()
            return SchemaDescription(tables, indexes, views, triggers)
        }

        private fun normalize(sql: String) = sql.replace(Regex("\\s+"), " ")
            .replace(Regex(" ?([(),]) ?"), "$1").trim()

        /** Column and constraint definitions, order-insensitive (ALTER TABLE appends columns at the end). */
        private fun topLevelDefinitions(sql: String): List<String> {
            val body = normalize(sql).substringAfter("(").substringBeforeLast(")")
            val parts = mutableListOf<String>()
            var depth = 0
            val current = StringBuilder()
            for (c in body) {
                when {
                    c == '(' -> { depth++; current.append(c) }
                    c == ')' -> { depth--; current.append(c) }
                    c == ',' && depth == 0 -> { parts += current.toString().trim(); current.clear() }
                    else -> current.append(c)
                }
            }
            parts += current.toString().trim()
            return parts.sorted()
        }
    }
}

class SchemaParityTest {
    @Test
    fun sqlDelightSchemaCopyMatchesCanonicalMigrations() {
        val canonical = TestLedger.newDriver().also(TestLedger::migrate)
        val generated = TestLedger.newDriver().also { LedgerDb.Schema.create(it) }

        val expected = SchemaDescription.of(canonical)
        val actual = SchemaDescription.of(generated)

        assertEquals(expected.tables.keys, actual.tables.keys)
        expected.tables.forEach { (name, table) -> assertEquals("table $name", table, actual.tables[name]) }
        assertEquals(expected.indexes, actual.indexes)
        assertEquals(expected.views, actual.views)
        // Triggers are deliberately absent from the SQLDelight copy; the runtime database has all of them.
        val rules = setOf("validate_relationship_insert", "validate_relationship_update", "card_suffix_insert", "card_suffix_update")
        // Every synced table reports its inserts, updates and deletes; only the sync bookkeeping itself does not.
        val journal = (expected.tables.keys - setOf("sync_change", "sync_state"))
            .flatMap { table -> listOf("insert", "update", "delete").map { "sync_${table}_$it" } }
        assertEquals(rules + journal, expected.triggers)
        assertEquals(emptySet<String>(), actual.triggers)
    }
}
