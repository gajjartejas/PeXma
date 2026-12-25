package com.gajjartejas.expenses.data.export

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.gajjartejas.expenses.core.db.LedgerMigrations
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** What a checked export holds, to show before it replaces the ledger. */
data class RestorePreview(val manifest: ExportManifest, val transactions: Int, val documents: Int)

/**
 * Brings back a ledger from an export of everything. [read] unpacks and checks it beside the ledger in use, [accept] marks it
 * as wanted, and [atStart] puts it in place the next time the app starts, before anything opens the database.
 *
 * Every step of the exchange is a rename, and the state file says where it was, so it can stop anywhere and go on later.
 */
class LedgerRestore(
    private val folder: File,
    private val database: File,
    /** Holds the folders attachments and thumbnails. */
    private val files: File,
    /** Called before each step of the exchange, so that a test can stop it there. */
    private val step: () -> Unit = {},
) {
    private val new = File(folder, "new")
    private val old = File(folder, "old")
    private val failed = File(folder, "failed")
    private val state = File(folder, "state")

    /**
     * Unpacks an export. Throws an [ExportError] for anything that is not a complete export of everything. [open] opens a ledger
     * database and brings it up to this app's version, [thumbnail] makes a small copy of a picture. Documents that did not come
     * in the ZIP are taken from [loose], if it holds them in the folders that the database names.
     */
    fun read(
        input: InputStream, open: (File) -> SqlDriver, thumbnail: (source: File, target: File) -> Boolean, loose: File? = null, progress: Progress,
    ): RestorePreview {
        discard()
        check(File(new, ATTACHMENTS).mkdirs() && File(new, THUMBNAILS).mkdirs())
        try {
            val manifest = try {
                unpack(ZipInputStream(input.buffered(BUFFER)), progress)
            } catch (broken: ZipException) {
                throw ExportError("This ZIP file is damaged.", broken)
            } catch (broken: java.io.EOFException) {
                throw ExportError("This ZIP file is not complete.", broken)
            }
            progress.at(0, 0) // Checking a large database takes a while, and nobody knows how long.
            return check(manifest, open, thumbnail, loose)
        } catch (failure: Throwable) {
            new.deleteRecursively()
            throw failure
        }
    }

    private fun unpack(zip: ZipInputStream, progress: Progress): ExportManifest {
        val first = zip.nextEntry
        if (first?.name != ExportManifest.FILE) throw ExportError("This is not an export from Expenses. Choose the ZIP file as it was exported.")
        val text = zip.readNBytesCompat(MAX_MANIFEST) ?: throw ExportError("This is not an export from Expenses.")
        val manifest = runCatching { ExportManifest.read(text.decodeToString()) }.getOrNull()
        when {
            manifest == null || manifest.format != ExportManifest.FORMAT -> throw ExportError("This is not an export from Expenses.")
            manifest.version > ExportManifest.VERSION || manifest.ledgerVersion > LedgerMigrations.LATEST_VERSION ->
                throw ExportError("This export was made by a newer version of the app. Update the app first.")
            manifest.period != null ->
                throw ExportError("This export holds only ${manifest.period.from} to ${manifest.period.to}, so it cannot replace your ledger. Choose an export of all time.")
        }
        val total = manifest!!.database.size + manifest.documents.sumOf { it.size }
        val needed = total + manifest.database.size + SPARE
        if (needed > folder.usableSpace) throw ExportError("Not enough free space on this phone. Restoring needs about ${needed shr 20} MB.")

        // The places come from here, never from the names in the ZIP.
        val wanted = HashMap<String, Triple<File, Long, String>>()
        manifest.database.let { wanted[it.path] = Triple(File(new, ExportManifest.DATABASE), it.size, it.sha256) }
        for (document in manifest.documents) {
            if (!ID.matches(document.id)) throw ExportError("This export is damaged: a document has no valid ID.")
            wanted[document.path] = Triple(File(new, "$ATTACHMENTS/${document.id}"), document.size, document.sha256)
        }
        if (wanted.size != manifest.documents.size + 1) throw ExportError("This export is damaged: two documents share a name.")
        var done = 0L
        while (wanted.isNotEmpty()) {
            val entry = zip.nextEntry ?: throw ExportError("This export is not complete: ${wanted.keys.min()} is missing.")
            val (target, size, sha256) = wanted.remove(entry.name) ?: continue
            val digest = MessageDigest.getInstance("SHA-256")
            var read = 0L
            target.outputStream().use { out ->
                zip.pump { bytes, n ->
                    read += n
                    if (read > size) throw ExportError("${entry.name} is damaged in this export.")
                    digest.update(bytes, 0, n)
                    out.write(bytes, 0, n)
                    done += n
                    progress.at(done, total)
                }
                out.fd.sync()
            }
            if (read != size || digest.digest().hex() != sha256) throw ExportError("${entry.name} is damaged in this export.")
        }
        return manifest
    }

    private fun check(manifest: ExportManifest, open: (File) -> SqlDriver, thumbnail: (File, File) -> Boolean, loose: File?): RestorePreview {
        val file = File(new, ExportManifest.DATABASE)
        val arrived = manifest.documents.mapTo(HashSet()) { it.id }
        val driver = try { open(file) } catch (failure: Exception) { throw ExportError("The database in this export cannot be opened.", failure) }
        val (transactions, documents) = driver.use {
            fun rows(sql: String, columns: Int = 1): List<List<String?>> = driver.executeQuery(null, sql, { cursor ->
                val found = mutableListOf<List<String?>>()
                while (cursor.next().value) found += (0 until columns).map(cursor::getString)
                QueryResult.Value(found)
            }, 0).value
            try {
                if (rows("PRAGMA quick_check") != listOf(listOf("ok"))) throw ExportError("The database in this export is damaged.")
                if (rows("PRAGMA foreign_key_check").isNotEmpty()) throw ExportError("The database in this export is damaged: some records refer to others that are missing.")
                val records = rows("SELECT id, local_path, thumbnail_path, file_name, size_bytes FROM attachment", 5)
                driver.execute(null, "UPDATE sync_state SET value = '1' WHERE key = 'applying'", 0) // These are not changes to the records.
                for ((id, path, small, name, size) in records) {
                    if (id == null || !ID.matches(id)) throw ExportError("The database in this export is damaged: a document has no valid ID.")
                    if (id !in arrived && manifest.documentsIncluded && id !in manifest.missingFiles) throw ExportError("This export is not complete: the document ${name ?: id} is missing.")
                    // Files keep the name this app gave them. Any other place, such as one outside the app's folder, is replaced.
                    val place = path?.takeIf { OWN_FILE.matches(it) && it.startsWith("$ATTACHMENTS/$id.") }
                        ?: "$ATTACHMENTS/$id.${name.orEmpty().substringAfterLast('.', "").takeIf(EXTENSION::matches) ?: "bin"}"
                    val target = File(new, place)
                    if (id in arrived) move(File(new, "$ATTACHMENTS/$id"), target)
                    else if (loose != null && size != null) File(loose, place).takeIf { it.isFile && it.length() == size.toLong() }?.let { move(it, target) }
                    val thumb = small?.let { "$THUMBNAILS/$id.jpg" }
                    if (thumb != null && target.exists()) thumbnail(target, File(new, thumb))
                    if (place != path || thumb != small) {
                        driver.execute(null, "UPDATE attachment SET local_path = ?, thumbnail_path = ? WHERE id = ?", 3) {
                            bindString(0, place); bindString(1, thumb); bindString(2, id)
                        }
                    }
                }
                driver.execute(null, "UPDATE sync_state SET value = '0' WHERE key = 'applying'", 0)
                val live = rows("SELECT count(*) FROM financial_transaction WHERE status IN ('POSTED', 'PENDING')").single().first()!!.toInt()
                rows("PRAGMA wal_checkpoint(TRUNCATE)")
                live to records.size
            } catch (failure: ExportError) {
                throw failure
            } catch (failure: Exception) {
                throw ExportError("The database in this export is not one this app can use.", failure)
            }
        }
        // Closing the last connection folds everything into the one file.
        if (File(file.path + "-wal").run { exists() && length() > 0 }) throw ExportError("The database in this export could not be prepared.")
        SIDE_FILES.forEach { File(file.path + it).delete() }
        return RestorePreview(manifest, transactions, documents)
    }

    /** Forgets an export that was read but not wanted, or only read in part. */
    fun discard() {
        check(!state.exists()) { "A restore is under way" }
        folder.deleteRecursively()
    }

    /** From here on, the next start of the app exchanges the ledgers. */
    fun accept() {
        check(File(new, ExportManifest.DATABASE).isFile) { "Nothing to restore" }
        write(READY)
    }

    enum class Outcome { NONE, RESTORED, FAILED }

    /**
     * Call this before the database is opened. [opens] tries the restored ledger. If it throws, or if the app does not get as
     * far as [confirm] in a few starts, the previous ledger comes back.
     */
    fun atStart(opens: () -> Unit): Outcome {
        val now = runCatching { state.readText() }.getOrNull()
        if (now == null) return Outcome.NONE
        if (now == BACK) return goBack()
        val tries = now.removePrefix(TRIED).toIntOrNull() ?: 0
        if (tries >= MAX_TRIES) return goBack()
        if (now == READY) exchange()
        write("$TRIED${tries + 1}")
        return try {
            opens()
            Outcome.RESTORED
        } catch (_: Exception) {
            goBack()
        }
    }

    /** The restored ledger is loaded and shown, so the previous one can go. */
    fun confirm() {
        state.delete()
        folder.deleteRecursively()
    }

    private fun exchange() {
        old.mkdirs()
        val fresh = File(new, ExportManifest.DATABASE)
        if (fresh.exists()) {
            SIDE_FILES.forEach { move(File(database.path + it), File(old, ExportManifest.DATABASE + it)) }
            move(database, File(old, ExportManifest.DATABASE))
            database.parentFile?.mkdirs()
            move(fresh, database)
        }
        for (name in listOf(ATTACHMENTS, THUMBNAILS)) {
            if (!File(new, name).exists()) continue
            move(File(files, name), File(old, name))
            move(File(new, name), File(files, name))
        }
    }

    private fun goBack(): Outcome {
        write(BACK)
        failed.mkdirs()
        val previous = File(old, ExportManifest.DATABASE)
        if (previous.exists()) {
            SIDE_FILES.forEach { move(File(database.path + it), File(failed, ExportManifest.DATABASE + it)) }
            move(database, File(failed, ExportManifest.DATABASE))
            move(previous, database)
        }
        SIDE_FILES.forEach { move(File(old, ExportManifest.DATABASE + it), File(database.path + it)) }
        for (name in listOf(ATTACHMENTS, THUMBNAILS)) {
            if (!File(old, name).exists()) continue
            move(File(files, name), File(failed, name))
            move(File(old, name), File(files, name))
        }
        state.delete()
        return Outcome.FAILED
    }

    /** Moves a file or folder, if it is there. */
    private fun move(from: File, to: File) {
        if (!from.exists()) return
        step()
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun write(value: String) {
        val next = File(folder, "state.next")
        next.outputStream().use { it.write(value.toByteArray()); it.fd.sync() }
        move(next, state)
    }

    private companion object {
        const val ATTACHMENTS = "attachments"
        const val THUMBNAILS = "thumbnails"
        const val READY = "ready"
        const val TRIED = "tried "
        const val BACK = "back"
        const val MAX_TRIES = 3
        const val MAX_MANIFEST = 64 shl 20
        const val SPARE = 50L shl 20
        val SIDE_FILES = listOf("-wal", "-shm", "-journal")
        val ID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        val EXTENSION = Regex("[A-Za-z0-9]{1,10}")
        val OWN_FILE = Regex("attachments/[0-9a-f-]{36}\\.[A-Za-z0-9]{1,10}")

        /** The rest of an entry, or null when it is longer than any real one. */
        fun InputStream.readNBytesCompat(limit: Int): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            pump { bytes, n ->
                out.write(bytes, 0, n)
                if (out.size() > limit) return null
            }
            return out.toByteArray()
        }
    }
}
