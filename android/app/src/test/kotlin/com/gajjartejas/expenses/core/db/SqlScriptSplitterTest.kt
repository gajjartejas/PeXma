package com.gajjartejas.expenses.core.db

import com.gajjartejas.expenses.TestLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SqlScriptSplitterTest {
    @Test
    fun splitsInitialMigrationIntoOneStatementPerCreate() {
        val script = TestLedger.script(1)
        val statements = SqlScriptSplitter.split(script)
        val creates = Regex("^CREATE ", RegexOption.MULTILINE).findAll(script).count()
        assertEquals(creates, statements.count { it.kind == StatementKind.SCHEMA })
        assertEquals(StatementKind.PRAGMA_FOREIGN_KEYS, statements.first().kind)
        assertEquals("BEGIN IMMEDIATE", statements[1].sql)
        assertEquals(StatementKind.PRAGMA_USER_VERSION, statements[statements.size - 2].kind)
        assertEquals("COMMIT", statements.last().sql)
        val triggers = statements.filter { it.sql.startsWith("CREATE TRIGGER") }
        assertEquals(2, triggers.size)
        triggers.forEach {
            assertTrue(it.sql, it.sql.endsWith("END"))
            assertTrue(it.sql.contains("RAISE(ABORT, 'Reversal link requires a reversal')"))
        }
    }

    @Test
    fun splitsMobileMigration() {
        val statements = SqlScriptSplitter.split(TestLedger.script(2)).filter { it.kind == StatementKind.SCHEMA }
        assertEquals(
            listOf("CREATE TABLE", "CREATE INDEX", "ALTER TABLE", "UPDATE payment_source", "CREATE TRIGGER", "CREATE TRIGGER"),
            statements.map { s -> s.sql.split(Regex("\\s+")).take(2).joinToString(" ") },
        )
    }

    @Test
    fun keepsSemicolonsInsideLiteralsAndDropsComments() {
        val statements = SqlScriptSplitter.split(
            """
            -- a comment; with a semicolon
            INSERT INTO t VALUES ('a;b', "c;d"); /* block; comment */
            CREATE TRIGGER x AFTER INSERT ON t BEGIN SELECT CASE WHEN 1 THEN 2 END; UPDATE t SET a = 1; END;
            SELECT 1
            """.trimIndent(),
        )
        assertEquals(3, statements.size)
        assertEquals("INSERT INTO t VALUES ('a;b', \"c;d\")", statements[0].sql)
        assertTrue(statements[1].sql.endsWith("UPDATE t SET a = 1; END"))
        assertEquals("SELECT 1", statements[2].sql)
    }
}
