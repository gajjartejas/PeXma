package com.gajjartejas.expenses.data.export

import app.cash.sqldelight.Transacter
import com.gajjartejas.expenses.core.db.LedgerMigrations
import com.gajjartejas.expenses.core.model.AttachmentRecord
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.reporting.SpendingEngine
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes a ZIP with the spreadsheets, documents and database of a period, or of everything. Files go through one at a time,
 * so the size of the ledger does not matter. Matches web/src/export/export.ts.
 */
class LedgerExport(
    private val folder: File,
    private val database: File,
    private val ledger: Transacter,
    /** The last change that the database holds. */
    private val lastChange: () -> Long,
    private val script: (String) -> String,
    private val open: PlainDatabase.Opener,
    /** The stored file of a document. */
    private val file: (AttachmentRecord) -> File,
) {
    /**
     * [engine] is asked for the reports as they are now, after the database was copied. Returns what the ZIP holds.
     */
    fun write(target: OutputStream, engine: () -> SpendingEngine?, period: DateRange?, withDocuments: Boolean, at: Instant, progress: Progress): ExportManifest {
        folder.deleteRecursively()
        check(folder.mkdirs())
        val needed = database.length() * 3 + SPARE
        if (needed > folder.usableSpace) throw ExportError("Not enough free space on this phone. The export needs about ${needed shr 20} MB for a moment.")
        try {
            val (reports, copy) = copyLedger(engine)
            val contents = ExportContents(reports.snapshot, period, reports.context.zone)
            val (here, missing) = (if (withDocuments) contents.documents.entries.toList() else emptyList()).partition { file(it.key).isFile }
            // Every file is read twice: once to describe it in the manifest, which comes first, and once to pack it.
            var done = 0L
            val total = copy.length() + 2 * here.sumOf { file(it.key).length() }
            fun advance(bytes: Int) { done += bytes; progress.at(minOf(done, total), total) }

            prepare(copy, period?.let { it.startIso(contents.zone) to it.endExclusiveIso(contents.zone) })
            advance(0)
            val ledgerFile = measure(copy)
            val documents = here.map { (record, path) -> Triple(record, path, measure(file(record), ::advance)) }
            val manifest = ExportManifest(
                format = ExportManifest.FORMAT, version = ExportManifest.VERSION, madeBy = "android", createdAt = Iso.instant(at),
                ledgerVersion = LedgerMigrations.LATEST_VERSION, period = period?.let { ExportManifest.Period(it.from.toString(), it.to.toString()) },
                timeZone = reports.context.zone.id, currency = reports.context.currency, transactions = contents.events.count { it.isLive },
                database = ExportManifest.Packed(ExportManifest.DATABASE, ledgerFile.size, ledgerFile.sha256),
                documentsIncluded = withDocuments, missingFiles = missing.map { it.key.id },
                documents = documents.map { (record, path, measured) -> ExportManifest.Document(record.id, path, measured.size, measured.sha256) },
            )
            ZipOutputStream(target.buffered(BUFFER)).use { zip ->
                zip.setLevel(Deflater.BEST_SPEED)
                fun entry(name: String, content: (OutputStream) -> Unit) {
                    zip.putNextEntry(ZipEntry(name).apply { time = at.toEpochMilli() })
                    content(zip)
                    zip.closeEntry()
                }
                // The manifest and the database come first, so that a restore can refuse early.
                entry(ExportManifest.FILE) { it.write(manifest.write().toByteArray()) }
                entry(ExportManifest.DATABASE) { out -> copy.inputStream().use { input -> input.pump { bytes, n -> out.write(bytes, 0, n); advance(n) } } }
                for ((name, write) in Spreadsheets(reports, contents, here.associate { it.key to it.value }).files) {
                    entry(name) { out -> out.writer().run { append('\uFEFF'); write(this); flush() } } // The mark tells Excel it is UTF-8.
                }
                for ((record, path, measured) in documents) {
                    // Photos and PDFs hardly shrink, so they are stored as they are. That needs the size and checksum beforehand.
                    val stored = ZipEntry(path).apply {
                        time = at.toEpochMilli(); method = ZipEntry.STORED; size = measured.size; compressedSize = measured.size; crc = measured.crc32
                    }
                    zip.putNextEntry(stored)
                    file(record).inputStream().use { input -> input.pump { bytes, n -> zip.write(bytes, 0, n); advance(n) } }
                    zip.closeEntry()
                }
            }
            return manifest
        } finally {
            folder.deleteRecursively()
        }
    }

    /** Copies the database at a moment for which the reports are ready too. */
    private fun copyLedger(engine: () -> SpendingEngine?): Pair<SpendingEngine, File> {
        val copy = File(folder, "copy.db")
        repeat(ATTEMPTS) {
            // Nothing can be saved meanwhile, so the two files belong together. The second holds the latest changes.
            val seq = ledger.transactionWithResult {
                for (part in listOf("", "-wal")) {
                    val source = File(database.path + part)
                    val target = File(copy.path + part)
                    if (source.exists()) source.copyTo(target, overwrite = true) else target.delete()
                }
                lastChange()
            }
            reportsAt(seq, engine)?.let { return it to copy }
        }
        throw ExportError("The ledger kept changing during the export. Try again in a moment.")
    }

    /** The reports for this change, which may take a moment to arrive. Null when the ledger has changed since. */
    private fun reportsAt(seq: Long, engine: () -> SpendingEngine?): SpendingEngine? {
        repeat(WAIT) {
            val reports = engine()
            val shown = reports?.snapshot?.seq ?: -1
            if (shown == seq) return reports
            if (shown > seq) return null
            Thread.sleep(PAUSE)
        }
        return null
    }

    /** Turns the copy into the database to hand out: one plain file. */
    private fun prepare(copy: File, period: Pair<String, String>?) {
        val small = File(folder, "small.db")
        open.open(copy).use { db ->
            foldIn(db)
            if (period != null) {
                db.execute("CREATE TEMP TABLE period(start TEXT, finish TEXT)")
                db.execute("INSERT INTO period VALUES (?, ?)", period.first, period.second)
            }
            db.execute("BEGIN")
            LedgerMigrations.bodyStatements(script(if (period == null) "export-whole.sql" else "export-period.sql")).forEach { db.execute(it) }
            db.execute("COMMIT")
            // Leaves nothing of the deleted records behind. The first way needs no memory for it, but came with Android 11.
            if (period != null) {
                val (major, minor) = db.column("SELECT sqlite_version()").single()!!.split('.').map(String::toInt)
                if (major > 3 || minor >= 27) db.execute("VACUUM INTO ?", small.path) else db.execute("VACUUM")
            }
        }
        if (small.exists()) check(small.renameTo(copy)) { "The copy could not be replaced" }
        check(!File(copy.path + "-wal").exists()) { "The copy is not one file" }
    }

    private companion object {
        const val ATTEMPTS = 5
        const val WAIT = 100
        const val PAUSE = 50L
        const val SPARE = 20L shl 20
    }
}

internal const val BUFFER = 256 * 1024

/** Makes a copy of the ledger one plain file. Nobody needs the copy if that fails halfway, so it goes without a safety net. */
internal fun foldIn(copy: PlainDatabase) {
    copy.column("PRAGMA journal_mode = DELETE") // Folds the latest changes in.
    copy.column("PRAGMA journal_mode = OFF")
    copy.column("PRAGMA synchronous = OFF")
    copy.column("PRAGMA foreign_keys = OFF")
}

internal class Measured(val size: Long, val crc32: Long, val sha256: String)

internal fun measure(file: File, advance: (Int) -> Unit = {}): Measured {
    val crc = CRC32()
    val digest = MessageDigest.getInstance("SHA-256")
    var size = 0L
    file.inputStream().use { input -> input.pump { bytes, n -> crc.update(bytes, 0, n); digest.update(bytes, 0, n); size += n; advance(n) } }
    return Measured(size, crc.value, digest.digest().hex())
}

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

/** Reads to the end, a piece at a time. */
internal inline fun InputStream.pump(each: (ByteArray, Int) -> Unit) {
    val buffer = ByteArray(BUFFER)
    while (true) {
        val n = read(buffer)
        if (n < 0) return
        each(buffer, n)
    }
}
