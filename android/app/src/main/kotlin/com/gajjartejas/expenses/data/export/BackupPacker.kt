package com.gajjartejas.expenses.data.export

import com.gajjartejas.expenses.core.db.LedgerMigrations
import com.gajjartejas.expenses.core.time.Iso
import java.io.File
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Prepares what Android backs up: the ledger as a small export that [LedgerRestore] can read, and the documents that fit.
 * It works from the files alone, because Android may make a backup without starting the app.
 */
class BackupPacker(
    private val folder: File,
    private val database: File,
    /** Holds the folder attachments. */
    private val files: File,
    private val open: PlainDatabase.Opener,
    private val script: (String) -> String,
    /** Runs something while nothing can be saved in the ledger. */
    private val hold: (() -> Unit) -> Unit,
) {
    /** [documents] are those that fit, and [of] how many the ledger has here. */
    class Packed(val ledger: File, val documents: List<File>, val of: Int, val bytes: Long)

    /** Returns null when not even the ledger fits into [quota] bytes. The ZIP is left at [target]. */
    fun pack(target: File, quota: Long, at: Instant): Packed? {
        folder.deleteRecursively()
        check(folder.mkdirs())
        try {
            val copy = File(folder, "copy.db")
            hold {
                for (part in listOf("", "-wal")) File(database.path + part).let { if (it.exists()) it.copyTo(File(copy.path + part), overwrite = true) }
            }
            val here = open.open(copy).use { db ->
                writeZip(target, copy, db, at)
                db.column("SELECT local_path FROM attachment ORDER BY created_at DESC, id").mapNotNull { path ->
                    path?.takeIf(OWN_FILE::matches)?.let { File(files, it) }?.takeIf(File::isFile)
                }
            }
            var left = quota - MARGIN - sizeInBackup(target)
            if (left < 0) return null
            // The newest first. A large one that does not fit makes room for smaller ones.
            val documents = here.filter { file -> (sizeInBackup(file) <= left).also { fits -> if (fits) left -= sizeInBackup(file) } }
            return Packed(target, documents, here.size, target.length() + documents.sumOf(File::length))
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun writeZip(target: File, copy: File, db: PlainDatabase, at: Instant) {
        foldIn(db)
        db.execute("BEGIN")
        LedgerMigrations.bodyStatements(script("export-whole.sql")).forEach { db.execute(it) }
        db.execute("COMMIT")
        fun one(sql: String) = db.column(sql).singleOrNull()
        val measured = measure(copy)
        val manifest = ExportManifest(
            format = ExportManifest.FORMAT, version = ExportManifest.VERSION, madeBy = "android", createdAt = Iso.instant(at),
            ledgerVersion = one("PRAGMA user_version")!!.toInt(), period = null,
            timeZone = one("SELECT value FROM app_setting WHERE key = 'reporting_zone'") ?: "UTC",
            currency = one("SELECT value FROM app_setting WHERE key = 'reporting_currency'") ?: "INR",
            transactions = one("SELECT count(*) FROM financial_transaction WHERE status IN ('POSTED', 'PENDING')")!!.toInt(),
            database = ExportManifest.Packed(ExportManifest.DATABASE, measured.size, measured.sha256),
            // They travel beside this file, because together they can be too large to pack twice.
            documentsIncluded = false, documents = emptyList(), missingFiles = emptyList(),
        )
        target.parentFile!!.mkdirs()
        ZipOutputStream(target.outputStream().buffered(BUFFER)).use { zip ->
            zip.putNextEntry(ZipEntry(ExportManifest.FILE))
            zip.write(manifest.write().toByteArray())
            zip.putNextEntry(ZipEntry(ExportManifest.DATABASE))
            copy.inputStream().use { input -> input.pump { bytes, n -> zip.write(bytes, 0, n) } }
            zip.closeEntry()
        }
    }

    companion object {
        /** Settings, headers and whatever else Android adds. */
        const val MARGIN = 256L * 1024
        val OWN_FILE = Regex("attachments/[0-9a-f-]{36}\\.[A-Za-z0-9]{1,10}")

        /** Android sends files as a tar archive, with headers and in blocks of 512 bytes. */
        fun sizeInBackup(file: File): Long = (file.length() + 511) / 512 * 512 + 2048
    }
}
