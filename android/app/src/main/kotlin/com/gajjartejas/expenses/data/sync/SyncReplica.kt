package com.gajjartejas.expenses.data.sync

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.db.LedgerDb
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** A whole record: its root row and the rows that belong to it, by table. */
@Serializable
data class RecordData(val row: JsonObject, val parts: Map<String, List<JsonObject>>)

/** One record's latest change. [data] is null when the record was deleted. */
@Serializable
data class Change(val kind: String, val id: String, val changedAt: String, val data: RecordData?)

/**
 * Every kind of record that syncs, ordered so that each comes after those it refers to. [parts] are tables whose rows
 * travel with the record, with the column that points back to it. Matches KINDS in web/src/sync/replica.ts.
 */
private enum class RecordKind(val table: String, val key: String = "id", val parts: Map<String, String> = emptyMap()) {
    SETTING("app_setting", key = "key"),
    ATTACHMENT("attachment"),
    PAYMENT_SOURCE("payment_source", parts = mapOf("payment_source_attachment" to "payment_source_id")),
    PAYMENT_METHOD("payment_method"),
    CATEGORY("category"),
    PLATFORM("platform"),
    ITEM("item", parts = mapOf("item_category" to "item_id", "item_attachment" to "item_id")),
    EXPENSE("expense", parts = mapOf("expense_item" to "expense_id", "expense_category" to "expense_id", "expense_attachment" to "expense_id")),
    TRANSACTION(
        "financial_transaction",
        parts = mapOf(
            "account_entry" to "transaction_id", "account_conversion" to "transaction_id", "budget_valuation" to "transaction_id",
            "transaction_category" to "transaction_id", "category_allocation" to "transaction_id",
            "financial_transaction_attachment" to "financial_transaction_id",
        ),
    ),
    RELATIONSHIP("transaction_relationship"),
    BUDGET("budget"),
    RECURRING("recurring_expense"),
    SNAPSHOT("balance_snapshot"),
    AUDIT("audit_log");

    companion object {
        fun of(name: String): RecordKind =
            entries.find { it.name.lowercase() == name } ?: throw SyncError("Update this app to sync with the server", SyncError.Kind.REFUSED)
    }
}

/**
 * Reads and writes whole records with their change times. A record travels with its parts, so it is always one side's
 * complete version and never a mixture. The server decides which change is newest, and this device takes its answer.
 */
class SyncReplica(private val db: LedgerDb, private val driver: SqlDriver) {
    data class Unsent(val seq: Long, val kind: String, val id: String, val changedAt: String, val deleted: Boolean)

    private data class Column(val name: String, val type: String)

    private val columns = HashMap<String, List<Column>>()
    private val sync = db.syncQueries

    /** How far this device has read the server's changes, and how much of its own journal it has sent. */
    val cursor: Long get() = state("cursor")
    val sent: Long get() = state("sent")

    private fun state(key: String): Long = sync.stateValue(key).executeAsOneOrNull()?.toLongOrNull() ?: 0

    /** Changes made on this device that have not been sent, each after the records it refers to. */
    fun unsent(): List<Unsent> {
        val parents = db.catalogQueries.allCategories().executeAsList().associate { it.id to it.parent_id }
        fun depth(category: String): Int = generateSequence(category) { parents[it] }.take(parents.size + 1).count()
        return sync.unsentChanges(sent).executeAsList()
            .map { Unsent(it.seq, it.kind, it.record_id, it.changed_at, it.deleted == 1L) }
            .sortedWith(
                // Deletions go last and in reverse, so nothing is deleted before the records that refer to it.
                compareBy<Unsent> { it.deleted }.thenBy { RecordKind.of(it.kind).ordinal * if (it.deleted) -1 else 1 }
                    .thenBy { if (it.kind == "category") depth(it.id) else 0 }.thenBy { it.seq },
            )
    }

    fun read(change: Unsent): Change {
        val kind = RecordKind.of(change.kind)
        val row = if (change.deleted) null else rows(kind.table, kind.key, change.id).singleOrNull()
        return Change(change.kind, change.id, change.changedAt, row?.let { root ->
            RecordData(root, kind.parts.mapValues { (table, column) -> rows(table, column, change.id) })
        })
    }

    /**
     * Stores what the server sent and the new positions, as one transaction. Returns how many records changed here.
     * The journal ignores these writes, so they are not sent back.
     *
     * A record edited here since [sentUpTo] keeps that edit until the next sync, when the server decides. The same goes
     * for a record that needs one just deleted here. In both cases the cursor stays, so the server's version comes again.
     */
    fun receive(changes: List<Change>, cursor: Long, sentUpTo: Long): Int = db.transactionWithResult {
        driver.execute(null, "PRAGMA defer_foreign_keys = ON", 0) // Parents and children arrive together.
        sync.setState("applying", "1")
        val unsent = sync.unsentChanges(sentUpTo).executeAsList()
        val waiting = unsent.mapTo(HashSet()) { it.kind to it.record_id }
        // Records that will not exist here after this, by table and ID.
        val absent = unsent.filter { it.deleted == 1L }.mapTo(HashSet()) { RecordKind.of(it.kind).table to it.record_id }

        val latest = LinkedHashMap<Pair<String, String>, Change>()
        changes.forEach { latest.remove(it.kind to it.id); latest[it.kind to it.id] = it }
        val (deletions, others) = latest.values.partition { it.data == null }
        var applied = 0
        var skipped = false
        // What a record refers to comes before it, and goes after it.
        for (change in others.sortedBy { RecordKind.of(it.kind).ordinal }) {
            val kind = RecordKind.of(change.kind)
            val rivals = rivals(kind, change)
            if (change.kind to change.id in waiting || rivals.any { change.kind to it in waiting } || needs(kind, change.data!!, absent)) {
                if (rows(kind.table, kind.key, change.id).isEmpty()) absent += kind.table to change.id
                skipped = true
                continue
            }
            // The server has already removed these; their removal is among the deletions.
            rivals.forEach { delete(kind.table, "id", it) }
            store(kind, change)
            applied++
        }
        for (change in deletions.sortedByDescending { RecordKind.of(it.kind).ordinal }) {
            val kind = RecordKind.of(change.kind)
            if (isReferenced(kind, change.id)) {
                // A record made here still uses it. Keep it, and send it to the server again as the newest version.
                sync.forgetChange(change.kind, change.id)
                sync.recordChange(change.kind, change.id, Iso.instant(Instant.now()), 0, null)
            } else if (change.kind to change.id in waiting) {
                skipped = true
            } else {
                store(kind, change)
                applied++
            }
        }
        sync.setState("applying", "0")
        if (!skipped) sync.setState("cursor", cursor.toString())
        sync.setState("sent", maxOf(sent, sentUpTo).toString())
        applied
    }

    /** Treats every record as unsent, for a new server or one restored from a backup. Equal versions change nothing. */
    fun startOver() = db.transaction {
        sync.forgetOrigins()
        sync.setState("cursor", "0")
        sync.setState("sent", "0")
    }

    fun linksTouching(transactions: List<String>): List<String> =
        transactions.flatMap { sync.linksOf(it).executeAsList() }.distinct()

    /** Deletes records and their parts as a change made here. One that something else still uses stays; returns its name. */
    fun deleteRecords(records: Map<String, List<String>>): List<String> = db.transactionWithResult {
        val kept = mutableListOf<String>()
        records.entries.sortedByDescending { RecordKind.of(it.key).ordinal }.forEach { (name, ids) ->
            val kind = RecordKind.of(name)
            for (id in ids) {
                val row = rows(kind.table, kind.key, id).singleOrNull() ?: continue
                // Observed balances mean nothing without their account.
                if (kind == RecordKind.PAYMENT_SOURCE && !isReferenced(kind, id, except = "balance_snapshot")) delete("balance_snapshot", "payment_source_id", id)
                if (isReferenced(kind, id)) {
                    kept += row["name"]?.jsonPrimitive?.contentOrNull ?: row["title"]?.jsonPrimitive?.contentOrNull ?: "A record"
                    continue
                }
                kind.parts.forEach { (table, column) -> delete(table, column, id) }
                delete(kind.table, kind.key, id)
                delete("audit_log", "entity_id", id)
            }
        }
        kept
    }

    private data class Reference(val table: String, val column: String, val to: String)

    /** Every column that refers to another table, from the schema itself. */
    private val references: List<Reference> by lazy {
        val tables = driver.executeQuery(null, "SELECT name FROM sqlite_master WHERE type = 'table'", { cursor ->
            QueryResult.Value(buildList { while (cursor.next().value) add(cursor.getString(0)!!) })
        }, 0).value
        tables.flatMap { table ->
            driver.executeQuery(null, "PRAGMA foreign_key_list($table)", { cursor ->
                QueryResult.Value(buildList { while (cursor.next().value) add(Reference(table, cursor.getString(3)!!, cursor.getString(2)!!)) })
            }, 0).value
        }
    }

    /** True when a record or one of its parts refers to something in [absent]. */
    private fun needs(kind: RecordKind, data: RecordData, absent: Set<Pair<String, String>>): Boolean {
        if (absent.isEmpty()) return false
        fun refers(table: String, row: JsonObject) = references.any { it.table == table && row[it.column]?.jsonPrimitive?.contentOrNull?.let { id -> it.to to id in absent } == true }
        return refers(kind.table, data.row) || data.parts.any { (table, rows) -> rows.any { refers(table, it) } }
    }

    /** True when a record other than itself still points to this one. */
    private fun isReferenced(kind: RecordKind, id: String, except: String? = null): Boolean =
        references.any { (table, column, to) ->
            to == kind.table && table != except && kind.parts[table] != column && driver.executeQuery(
                null, "SELECT EXISTS(SELECT 1 FROM $table WHERE $column = ?)", { cursor ->
                    cursor.next()
                    QueryResult.Value(cursor.getLong(0) == 1L)
                }, 1,
            ) { bindString(0, id) }.value
        }

    private fun store(kind: RecordKind, change: Change) {
        val data = change.data
        if (data == null) {
            kind.parts.forEach { (table, column) -> delete(table, column, change.id) }
            delete(kind.table, kind.key, change.id)
        } else {
            save(kind, change.id, data.row)
            kind.parts.forEach { (table, column) ->
                delete(table, column, change.id)
                data.parts[table].orEmpty().forEach { insert(table, it) }
            }
        }
        sync.forgetChange(change.kind, change.id)
        sync.recordChange(change.kind, change.id, change.changedAt, if (data == null) 1 else 0, SERVER)
    }

    /** Records here that cannot exist beside an incoming one, such as another link for the same cashback. */
    private fun rivals(kind: RecordKind, change: Change): List<String> {
        val row = change.data?.row ?: return emptyList()
        fun value(column: String) = row.getValue(column).jsonPrimitive.content
        return when (kind) {
            RecordKind.RELATIONSHIP -> sync.rivalLinks(change.id, value("source_transaction_id"), value("type"), value("target_transaction_id")).executeAsList()
            RecordKind.SNAPSHOT -> sync.rivalSnapshots(change.id, value("payment_source_id"), value("snapshot_date")).executeAsList()
            else -> emptyList()
        }
    }

    // Generic rows ----------------------------------------------------------------------------------------------------

    private fun columns(table: String): List<Column> = columns.getOrPut(table) {
        driver.executeQuery(null, "PRAGMA table_info($table)", { cursor ->
            val found = mutableListOf<Column>()
            while (cursor.next().value) found += Column(cursor.getString(1)!!, cursor.getString(2)!!.uppercase())
            QueryResult.Value(found)
        }, 0).value
    }

    private fun rows(table: String, key: String, id: String): List<JsonObject> {
        val columns = columns(table)
        return driver.executeQuery(null, "SELECT ${columns.joinToString { it.name }} FROM $table WHERE $key = ? ORDER BY rowid", { cursor ->
            val found = mutableListOf<JsonObject>()
            while (cursor.next().value) {
                found += JsonObject(columns.withIndex().associate { (index, column) ->
                    column.name to when (column.type) {
                        "INTEGER" -> cursor.getLong(index)?.let(::JsonPrimitive)
                        "REAL" -> cursor.getDouble(index)?.let(::JsonPrimitive)
                        else -> cursor.getString(index)?.let(::JsonPrimitive)
                    }.let { it ?: JsonNull }
                })
            }
            QueryResult.Value(found)
        }, 1) { bindString(0, id) }.value
    }

    private fun save(kind: RecordKind, id: String, row: JsonObject) {
        // SQLite on Android 8 has no upsert, and INSERT OR REPLACE would delete the row its parts refer to.
        if (rows(kind.table, kind.key, id).isEmpty()) return insert(kind.table, row)
        val present = columns(kind.table).filter { it.name in row }
        driver.execute(null, "UPDATE ${kind.table} SET ${present.joinToString { "${it.name} = ?" }} WHERE ${kind.key} = ?", present.size + 1) {
            present.forEachIndexed { index, column -> bind(index, column, row) }
            bindString(present.size, id)
        }
    }

    /** Only columns that exist in this schema are used, so nothing from the network becomes part of a statement. */
    private fun insert(table: String, row: JsonObject) {
        val present = columns(table).filter { it.name in row }
        driver.execute(null, "INSERT INTO $table(${present.joinToString { it.name }}) VALUES (${present.joinToString { "?" }})", present.size) {
            present.forEachIndexed { index, column -> bind(index, column, row) }
        }
    }

    private fun app.cash.sqldelight.db.SqlPreparedStatement.bind(index: Int, column: Column, row: JsonObject) {
        val text = row.getValue(column.name).jsonPrimitive.contentOrNull
        when (column.type) {
            "INTEGER" -> bindLong(index, text?.let { it.toLongOrNull() ?: it.toDouble().toLong() })
            "REAL" -> bindDouble(index, text?.toDouble())
            else -> bindString(index, text)
        }
    }

    private fun delete(table: String, key: String, id: String) {
        driver.execute(null, "DELETE FROM $table WHERE $key = ?", 1) { bindString(0, id) }
    }

    private companion object {
        const val SERVER = "server"
    }
}
