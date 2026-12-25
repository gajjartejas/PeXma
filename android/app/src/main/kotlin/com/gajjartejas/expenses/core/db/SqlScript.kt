package com.gajjartejas.expenses.core.db

enum class StatementKind {
    /** BEGIN, COMMIT, ROLLBACK or END outside a trigger body. */
    TRANSACTION_CONTROL,
    PRAGMA_FOREIGN_KEYS,
    PRAGMA_USER_VERSION,

    /** Everything else: DDL and data changes. */
    SCHEMA,
}

data class SqlStatement(val sql: String, val kind: StatementKind)

/**
 * Splits a migration script into single statements, because Android executes one statement per call.
 * Comments are dropped. Semicolons inside string literals, quoted identifiers and trigger bodies
 * (including nested CASE … END expressions) do not end a statement.
 */
object SqlScriptSplitter {
    fun split(script: String): List<SqlStatement> {
        val statements = mutableListOf<SqlStatement>()
        val current = StringBuilder()
        val words = mutableListOf<String>()
        var depth = 0
        var i = 0
        val n = script.length

        fun isTrigger(): Boolean {
            val upper = words.take(4).map { it.uppercase() }
            return upper.firstOrNull() == "CREATE" && "TRIGGER" in upper
        }

        fun onWord(word: String) {
            words += word
            if (!isTrigger()) return
            when (word.uppercase()) {
                "BEGIN", "CASE" -> depth++
                "END" -> depth--
            }
        }

        fun finish() {
            val sql = current.toString().trim()
            if (sql.isNotEmpty()) statements += SqlStatement(sql, classify(sql))
            current.clear()
            words.clear()
            depth = 0
        }

        while (i < n) {
            val c = script[i]
            when {
                c == '-' && i + 1 < n && script[i + 1] == '-' -> {
                    while (i < n && script[i] != '\n') i++
                    current.append('\n')
                    continue
                }
                c == '/' && i + 1 < n && script[i + 1] == '*' -> {
                    val end = script.indexOf("*/", i + 2)
                    i = if (end < 0) n else end + 2
                    current.append(' ')
                    continue
                }
                c == '\'' || c == '"' || c == '`' -> {
                    val quote = c
                    current.append(c)
                    i++
                    while (i < n) {
                        val q = script[i]
                        current.append(q)
                        i++
                        if (q == quote) {
                            if (i < n && script[i] == quote) { current.append(quote); i++ } else break
                        }
                    }
                    continue
                }
                c == '[' -> {
                    val end = script.indexOf(']', i)
                    val stop = if (end < 0) n else end + 1
                    current.append(script, i, stop)
                    i = stop
                    continue
                }
                c.isLetterOrDigit() || c == '_' -> {
                    val start = i
                    while (i < n && (script[i].isLetterOrDigit() || script[i] == '_')) i++
                    val word = script.substring(start, i)
                    current.append(word)
                    onWord(word)
                    continue
                }
                c == ';' -> {
                    if (depth <= 0) finish() else current.append(c)
                    i++
                    continue
                }
                else -> {
                    current.append(c)
                    i++
                }
            }
        }
        finish()
        return statements
    }

    private fun classify(sql: String): StatementKind {
        val normalized = sql.uppercase().replace(Regex("\\s+"), " ")
        return when {
            normalized.startsWith("BEGIN") || normalized.startsWith("COMMIT") ||
                normalized.startsWith("ROLLBACK") || normalized == "END" || normalized.startsWith("END TRANSACTION") ->
                StatementKind.TRANSACTION_CONTROL
            normalized.startsWith("PRAGMA FOREIGN_KEYS") -> StatementKind.PRAGMA_FOREIGN_KEYS
            normalized.startsWith("PRAGMA USER_VERSION") -> StatementKind.PRAGMA_USER_VERSION
            else -> StatementKind.SCHEMA
        }
    }
}

/** The canonical migrations in database/, in order. Version N is reached by applying script N. */
object LedgerMigrations {
    const val LATEST_VERSION = 5

    val fileNames: Map<Int, String> =
        mapOf(1 to "001_initial.sql", 2 to "002_mobile.sql", 3 to "003_sync.sql", 4 to "004_icons.sql", 5 to "005_document_tags.sql")

    fun fileName(version: Int): String = fileNames[version] ?: error("No migration for version $version")

    /** Statements for a host that owns the transaction and user_version (Android's open helper). */
    fun bodyStatements(script: String): List<String> =
        SqlScriptSplitter.split(script).filter { it.kind == StatementKind.SCHEMA }.map { it.sql }
}
