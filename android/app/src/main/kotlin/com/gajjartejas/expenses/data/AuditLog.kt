package com.gajjartejas.expenses.data

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import com.gajjartejas.expenses.core.model.AuditAction
import com.gajjartejas.expenses.core.model.AuditEntry
import com.gajjartejas.expenses.core.time.Iso
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reads the audit history from the database, a part at a time. */
class AuditLog(private val driver: SqlDriver) {
    /** Every entry about these records, given as entity type and ID. */
    suspend fun about(records: Collection<Pair<String, String>>): List<AuditEntry> = withContext(Dispatchers.IO) {
        records.groupBy({ it.first }, { it.second }).flatMap { (type, ids) ->
            ids.chunked(MAX_VALUES).flatMap { part -> entries("WHERE entity_type = ? AND entity_id IN (${part.joinToString { "?" }})", listOf(type) + part) }
        }
    }

    suspend fun countAbout(type: String, id: String): Int = withContext(Dispatchers.IO) {
        number("SELECT count(*) FROM audit_log WHERE entity_type = ? AND entity_id = ?", listOf(type, id))
    }

    /** Changes to every record or to one type, newest first. */
    suspend fun newest(type: String?, limit: Int): List<AuditEntry> = withContext(Dispatchers.IO) {
        entries("WHERE $ONCE${if (type == null) "" else " AND entity_type = ?"} ORDER BY created_at DESC, id LIMIT $limit", listOfNotNull(type))
    }

    /** The number of changes by entity type. */
    suspend fun counts(): Map<String, Int> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, Int>()
        query("SELECT entity_type, count(*) FROM audit_log WHERE $ONCE GROUP BY entity_type", emptyList()) { found[it.getString(0)!!] = it.getLong(1)!!.toInt() }
        found
    }

    private fun entries(where: String, values: List<String>): List<AuditEntry> {
        val found = ArrayList<AuditEntry>()
        query("SELECT id, entity_type, entity_id, action, previous_data, new_data, description, created_at FROM audit_log $where", values) {
            found += AuditEntry(
                it.getString(0)!!, it.getString(1)!!, it.getString(2)!!, AuditAction.valueOf(it.getString(3)!!), it.getString(4), it.getString(5), it.getString(6),
                Iso.parseInstant(it.getString(7)!!),
            )
        }
        return found
    }

    private fun number(sql: String, values: List<String>): Int {
        var n = 0
        query(sql, values) { n = it.getLong(0)!!.toInt() }
        return n
    }

    private fun query(sql: String, values: List<String>, read: (SqlCursor) -> Unit) {
        driver.executeQuery(null, sql, { cursor ->
            while (cursor.next().value) read(cursor)
            QueryResult.Unit
        }, values.size) { values.forEachIndexed(::bindString) }.value
    }

    private companion object {
        const val MAX_VALUES = 900

        /** A link is recorded on both of its transactions. This keeps the one on the transaction it starts from. */
        const val ONCE = "(action NOT LIKE 'RELATIONSHIP_%' OR coalesce(new_data, previous_data) LIKE '%\"source\":\"' || entity_id || '\"%')"
    }
}
