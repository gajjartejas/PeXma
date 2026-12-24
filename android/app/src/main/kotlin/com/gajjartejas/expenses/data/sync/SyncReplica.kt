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
internal enum class RecordKind(val table: String, val key: String = "id", val parts: Map<String, String> = emptyMap()) {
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

    /** What storing a part of the server's changes did. Something [skipped] has to come again with the next sync. */
    data class Received(val applied: Int, val skipped: Boolean)

    /**
     * How far a long download has come: what the server had at its start, the step it is at, its place in every step, and
     * whether something was [skipped] and has to come again.
     */
    data class Download(val latest: Long, val step: Int, val places: List<Long>, val skipped: Boolean = false) {
        fun at(step: Int, place: Long, now: Int = this.step) = copy(step = now, places = places.toMutableList().also { it[step] = place })
    }

    private data class Column(val name: String, val type: String)

    private val columns = HashMap<String, List<Column>>()
    private val sync = db.syncQueries

    /** How far this device has read the server's changes, and how much of its own journal it has sent. */
    val cursor: Long get() = state("cursor")
    val sent: Long get() = state("sent")

    /** The place in this device's own journal of its latest change. */
    val latest: Long get() = numbers("SELECT max(seq) FROM sync_change").firstOrNull() ?: 0

    private fun state(key: String): Long = sync.stateValue(key).executeAsOneOrNull()?.toLongOrNull() ?: 0

    /** A download that was interrupted, if the cursor is still where it began. */
    var download: Download?
        get() = sync.stateValue("download").executeAsOneOrNull()?.split(' ')?.mapNotNull(String::toLongOrNull)
            ?.takeIf { it.size == 4 + DOWNLOAD_STEPS.size && it[0] == cursor }?.let { Download(it[1], it[2].toInt(), it.drop(4), it[3] == 1L) }
        private set(value) {
            sync.setState("download", value?.run { (listOf(cursor, latest, step, if (skipped) 1 else 0) + places).joinToString(" ") }.orEmpty())
        }

    /**
     * Changes made on this device up to [upTo] that have not been sent, in parts of [size] and each after the records it
     * refers to. Only their places in the journal are held, so a ledger of any size can be sent. A record that changes
     * again before its turn is left for the next sync.
     */
    fun unsent(upTo: Long, size: Int): Sequence<List<Unsent>> = sequence {
        val from = sent
        fun places(kind: RecordKind, deleted: Int) = numbers(
            "SELECT seq FROM sync_change WHERE seq > $from AND seq <= $upTo AND origin IS NULL AND +kind = '${kind.name.lowercase()}' AND deleted = $deleted ORDER BY seq",
        )
        // Deletions go last and in reverse, so nothing is deleted before the records that refer to it.
        val all = RecordKind.entries.asSequence().flatMap { kind ->
            if (kind == RecordKind.CATEGORY) categoriesInOrder(places(kind, 0)).asSequence() else places(kind, 0).asSequence()
        } + RecordKind.entries.reversed().asSequence().flatMap { places(it, 1).asSequence() }
        for (part in all.chunked(size)) {
            val found = changesAt(part).associateBy { it.seq }
            yield(part.mapNotNull { found[it] })
        }
    }

    fun unsentCount(upTo: Long): Int = numbers("SELECT count(*) FROM sync_change WHERE seq > $sent AND seq <= $upTo AND origin IS NULL").first().toInt()

    private fun categoriesInOrder(places: List<Long>): List<Long> {
        val parents = db.catalogQueries.allCategories().executeAsList().associate { it.id to it.parent_id }
        fun depth(category: String): Int = generateSequence(category) { parents[it] }.take(parents.size + 1).count()
        return places.chunked(MAX_VALUES).flatMap(::changesAt).sortedBy { depth(it.id) }.map { it.seq }
    }

    private fun changesAt(places: List<Long>): List<Unsent> = driver.executeQuery(
        null, "SELECT seq, kind, record_id, changed_at, deleted FROM sync_change WHERE seq IN (${places.joinToString()})", { cursor ->
            QueryResult.Value(buildList {
                while (cursor.next().value) add(Unsent(cursor.getLong(0)!!, cursor.getString(1)!!, cursor.getString(2)!!, cursor.getString(3)!!, cursor.getLong(4) == 1L))
            })
        }, 0,
    ).value

    private fun numbers(sql: String): List<Long> = driver.executeQuery(null, sql, { cursor ->
        QueryResult.Value(buildList { while (cursor.next().value) cursor.getLong(0)?.let(::add) })
    }, 0).value

    /** Notes that the server has these, so that a sync that is interrupted later does not send them again. */
    fun accepted(changes: List<Unsent>) {
        for (part in changes.chunked(MAX_VALUES)) driver.execute(null, "UPDATE sync_change SET origin = '$SERVER' WHERE seq IN (${part.joinToString { it.seq.toString() }})", 0)
    }

    /** Whole records, read together for each kind, in the order asked for. */
    fun read(changes: List<Unsent>): List<Change> {
        val data = changes.filterNot { it.deleted }.groupBy({ it.kind }, { it.id }).flatMap { (name, ids) ->
            val kind = RecordKind.of(name)
            val parts = kind.parts.mapValues { (table, column) -> rows(table, column, ids) }
            rows(kind.table, kind.key, ids).map { (id, root) -> (name to id) to RecordData(root.single(), parts.mapValues { it.value[id].orEmpty() }) }
        }.toMap()
        return changes.map { Change(it.kind, it.id, it.changedAt, data[it.kind to it.id]) }
    }

    /**
     * Stores what the server sent and the new positions, as one transaction.
     * The journal ignores these writes, so they are not sent back.
     *
     * A record edited here since [sentUpTo] keeps that edit until the next sync, when the server decides. The same goes
     * for a record that needs one just deleted here. In both cases the cursor stays, so the server's version comes again.
     */
    fun receive(changes: List<Change>, cursor: Long, sentUpTo: Long): Received = db.transactionWithResult {
        val received = store(changes, Intake(sentUpTo))
        if (!received.skipped) sync.setState("cursor", cursor.toString())
        sync.setState("sent", maxOf(sent, sentUpTo).toString())
        received
    }

    /** Stores one part of a long download, all of one kind, and how far that brings it. The cursor stays until [finishDownload]. */
    fun receivePart(changes: List<Change>, next: Download, intake: Intake): Received = db.transactionWithResult {
        store(changes, intake).also { download = next.copy(skipped = next.skipped || it.skipped) }
    }

    /** Moves the cursor to the end of a download, unless something in it has to come again. */
    fun finishDownload() = db.transaction {
        download?.let { if (!it.skipped) sync.setState("cursor", it.latest.toString()) }
        download = null
    }

    /** What to leave alone while storing the server's changes: records changed here after [sentUpTo]. */
    inner class Intake(private var sentUpTo: Long) {
        private val waiting = HashSet<Pair<String, String>>()

        /** Records that this part refers to and that are here, by table and ID. */
        private val here = HashSet<Pair<String, String>>()

        internal fun isWaiting(kind: String, id: String) = (kind to id) in waiting

        /** Adds what was changed here since the last part, and looks up together everything that [changes] refer to. */
        internal fun look(changes: Collection<Change>) {
            val now = latest
            sync.unsentChanges(sentUpTo).executeAsList().forEach { waiting += it.kind to it.record_id }
            sentUpTo = maxOf(sentUpTo, now)
            here.clear()
            val wanted = HashMap<String, HashSet<String>>()
            changes.forEach { change -> change.data?.let { data -> eachReference(RecordKind.of(change.kind), data) { table, id -> wanted.getOrPut(table) { HashSet() } += id } } }
            wanted.forEach { (table, ids) -> present(table, "id", ids).forEach { here += table to it } }
        }

        private inline fun eachReference(kind: RecordKind, data: RecordData, found: (table: String, id: String) -> Unit) {
            for ((column, to) in references[kind.table].orEmpty()) data.row[column]?.jsonPrimitive?.contentOrNull?.let { found(to, it) }
            for ((table, rows) in data.parts) for ((column, to) in references[table].orEmpty()) {
                if (column != kind.parts[table]) for (row in rows) row[column]?.jsonPrimitive?.contentOrNull?.let { found(to, it) }
            }
        }

        /** True when a record or one of its parts refers to one that is not here, nor was stored a moment ago. */
        internal fun lacks(kind: RecordKind, data: RecordData): Boolean {
            var lacks = false
            eachReference(kind, data) { table, id -> if (!lacks && table to id !in here && present(table, "id", listOf(id)).isEmpty()) lacks = true }
            return lacks
        }

        /** True when a change refers to a record that is neither here nor among [changes]. */
        fun lacksSomethingFor(changes: List<Change>): Boolean {
            look(changes)
            val coming = changes.mapTo(HashSet()) { it.id }
            return changes.any { change ->
                change.data != null && !isWaiting(change.kind, change.id) && lacks(RecordKind.of(change.kind), change.data) &&
                    change.data.row["parent_id"]?.jsonPrimitive?.contentOrNull !in coming
            }
        }
    }

    private fun store(changes: List<Change>, intake: Intake): Received {
        driver.execute(null, "PRAGMA defer_foreign_keys = ON", 0) // Parents and children arrive together.
        sync.setState("applying", "1")

        val latest = LinkedHashMap<Pair<String, String>, Change>()
        changes.forEach { latest.remove(it.kind to it.id); latest[it.kind to it.id] = it }
        val (deletions, others) = latest.values.partition { it.data == null }
        intake.look(others)
        val known = others.groupBy({ it.kind }, { it.id }).mapValues { (name, ids) -> RecordKind.of(name).let { present(it.table, it.key, ids) } }
        var applied = 0
        var skipped = false
        // What a record refers to comes before it, and goes after it.
        for (change in parentsFirst(others.sortedBy { RecordKind.of(it.kind).ordinal })) {
            val kind = RecordKind.of(change.kind)
            val rivals = rivals(kind, change)
            if (intake.isWaiting(change.kind, change.id) || rivals.any { intake.isWaiting(change.kind, it) } || intake.lacks(kind, change.data!!)) {
                skipped = true
                continue
            }
            // The server has already removed these. Their removal may only come with a later part, so it is noted here too.
            rivals.forEach { store(kind, Change(change.kind, it, change.changedAt, null)); known.getValue(change.kind) -= it }
            store(kind, change, isNew = change.id !in known.getValue(change.kind))
            applied++
        }
        for (change in deletions.sortedByDescending { RecordKind.of(it.kind).ordinal }) {
            val kind = RecordKind.of(change.kind)
            if (isReferenced(kind, change.id)) {
                // A record made here still uses it. Keep it, and send it to the server again as the newest version.
                sync.noteChange(change.kind, change.id, Iso.instant(Instant.now()), 0, null)
            } else if (intake.isWaiting(change.kind, change.id)) {
                skipped = true
            } else {
                store(kind, change)
                applied++
            }
        }
        sync.setState("applying", "0")
        return Received(applied, skipped)
    }

    /** Treats every record as unsent, for a new server or one restored from a backup. Equal versions change nothing. */
    fun startOver() = db.transaction {
        sync.forgetOrigins()
        sync.setState("cursor", "0")
        sync.setState("sent", "0")
        sync.setState("download", "")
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

    /** Categories in an order that puts each after the one it belongs under, and everything else as it was. */
    private fun parentsFirst(changes: List<Change>): List<Change> {
        val categories = changes.filter { it.kind == "category" }.associateBy { it.id }
        fun depth(change: Change): Int = generateSequence(change) { c -> c.data?.row?.get("parent_id")?.jsonPrimitive?.contentOrNull?.let(categories::get) }.take(categories.size + 1).count()
        return changes.sortedBy { if (it.kind == "category") depth(it) else if (RecordKind.of(it.kind) < RecordKind.CATEGORY) 0 else Int.MAX_VALUE }
    }

    /** For each table, its columns that hold another record's ID and the table that is in, from the schema itself. */
    private val references: Map<String, List<Pair<String, String>>> by lazy {
        val tables = driver.executeQuery(null, "SELECT name FROM sqlite_master WHERE type = 'table'", { cursor ->
            QueryResult.Value(buildList { while (cursor.next().value) add(cursor.getString(0)!!) })
        }, 0).value
        tables.associateWith { table ->
            driver.executeQuery(null, "PRAGMA foreign_key_list($table)", { cursor ->
                QueryResult.Value(buildList { while (cursor.next().value) if (cursor.getString(4) == "id") add(cursor.getString(3)!! to cursor.getString(2)!!) })
            }, 0).value.distinct()
        }
    }

    /** True when a record other than itself still points to this one. */
    private fun isReferenced(kind: RecordKind, id: String, except: String? = null): Boolean =
        references.any { (table, columns) ->
            table != except && columns.any { (column, to) ->
                to == kind.table && kind.parts[table] != column && driver.executeQuery(
                    null, "SELECT EXISTS(SELECT 1 FROM $table WHERE $column = ?)", { cursor ->
                        cursor.next()
                        QueryResult.Value(cursor.getLong(0) == 1L)
                    }, 1,
                ) { bindString(0, id) }.value
            }
        }

    private fun store(kind: RecordKind, change: Change, isNew: Boolean = false) {
        val data = change.data
        if (data == null) {
            kind.parts.forEach { (table, column) -> delete(table, column, change.id) }
            delete(kind.table, kind.key, change.id)
        } else {
            if (isNew) insert(kind.table, data.row) else update(kind, change.id, data.row)
            kind.parts.forEach { (table, column) ->
                if (!isNew) delete(table, column, change.id)
                data.parts[table].orEmpty().forEach { insert(table, it) }
            }
        }
        sync.noteChange(change.kind, change.id, change.changedAt, if (data == null) 1 else 0, SERVER)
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

    private fun rows(table: String, key: String, id: String): List<JsonObject> = rows(table, key, listOf(id))[id].orEmpty()

    /** The rows that belong to each of these IDs, in the order they were added. */
    private fun rows(table: String, key: String, ids: List<String>): Map<String, List<JsonObject>> {
        val columns = columns(table)
        val owner = columns.indexOfFirst { it.name == key }
        val found = LinkedHashMap<String, MutableList<JsonObject>>()
        for (part in ids.chunked(MAX_VALUES)) {
            driver.executeQuery(null, "SELECT ${columns.joinToString { it.name }} FROM $table WHERE $key IN (${part.joinToString { "?" }}) ORDER BY rowid", { cursor ->
                while (cursor.next().value) {
                    found.getOrPut(cursor.getString(owner)!!) { mutableListOf() } += JsonObject(columns.withIndex().associate { (index, column) ->
                        column.name to when (column.type) {
                            "INTEGER" -> cursor.getLong(index)?.let(::JsonPrimitive)
                            "REAL" -> cursor.getDouble(index)?.let(::JsonPrimitive)
                            else -> cursor.getString(index)?.let(::JsonPrimitive)
                        }.let { it ?: JsonNull }
                    })
                }
                QueryResult.Unit
            }, part.size) { part.forEachIndexed(::bindString) }.value
        }
        return found
    }

    /** Which of these IDs a table holds. */
    private fun present(table: String, key: String, ids: Collection<String>): MutableSet<String> {
        val found = HashSet<String>()
        for (part in ids.chunked(MAX_VALUES)) {
            driver.executeQuery(null, "SELECT $key FROM $table WHERE $key IN (${part.joinToString { "?" }})", { cursor ->
                while (cursor.next().value) found += cursor.getString(0)!!
                QueryResult.Unit
            }, part.size) { part.forEachIndexed(::bindString) }.value
        }
        return found
    }

    /** Numbers for the statements that repeat, so that the driver keeps them ready. They stay clear of the generated ones. */
    private val statements = HashMap<String, Int>()
    private fun numberOf(sql: String): Int = statements.getOrPut(sql) { -1 - statements.size }

    /** An INSERT OR REPLACE would delete the row its parts refer to, and SQLite on Android 8 has no upsert. */
    private fun update(kind: RecordKind, id: String, row: JsonObject) {
        val present = columns(kind.table).filter { it.name in row }
        val sql = "UPDATE ${kind.table} SET ${present.joinToString { "${it.name} = ?" }} WHERE ${kind.key} = ?"
        driver.execute(numberOf(sql), sql, present.size + 1) {
            present.forEachIndexed { index, column -> bind(index, column, row) }
            bindString(present.size, id)
        }
    }

    /** Only columns that exist in this schema are used, so nothing from the network becomes part of a statement. */
    private fun insert(table: String, row: JsonObject) {
        val present = columns(table).filter { it.name in row }
        val sql = "INSERT INTO $table(${present.joinToString { it.name }}) VALUES (${present.joinToString { "?" }})"
        driver.execute(numberOf(sql), sql, present.size) {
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
        val sql = "DELETE FROM $table WHERE $key = ?"
        driver.execute(numberOf(sql), sql, 1) { bindString(0, id) }
    }

    companion object {
        private const val SERVER = "server"
        private const val MAX_VALUES = 900

        /** The steps of a long download: each kind of record after those it refers to, then deletions in reverse. */
        val DOWNLOAD_STEPS: List<Pair<String, Boolean>> =
            RecordKind.entries.map { it.name.lowercase() to false } + RecordKind.entries.reversed().map { it.name.lowercase() to true }
    }
}
