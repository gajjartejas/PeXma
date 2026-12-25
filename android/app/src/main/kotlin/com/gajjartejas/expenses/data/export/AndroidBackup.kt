package com.gajjartejas.expenses.data.export

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.BackupManager
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import com.gajjartejas.expenses.ExpensesApp
import com.gajjartejas.expenses.core.db.LedgerDatabaseOpener
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.data.AttachmentStore
import com.gajjartejas.expenses.ledger.IdGenerator
import java.io.File
import java.io.FileInputStream
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How the latest backup by Android went. */
@Serializable
data class BackupReport(val at: String, val result: Result, val bytes: Long = 0, val documents: Int = 0, val of: Int = 0) {
    enum class Result { SENT, NOT_ENCRYPTED, TOO_LARGE, FAILED }
}

/** The backup that Android itself makes: the switch for it, and what is known about the latest one. Both stay on this phone. */
class AndroidBackup(private val context: Context) {
    private val off = File(context.noBackupFilesDir, "android-backup.off")
    private val report = File(context.noBackupFilesDir, "android-backup.json")

    var isOn: Boolean
        get() = !off.exists()
        set(on) {
            if (on) off.delete() else off.writeText("")
            BackupManager.dataChanged(context.packageName)
        }

    var latest: BackupReport?
        get() = runCatching { Json.decodeFromString(BackupReport.serializer(), report.readText()) }.getOrNull()
        set(value) { if (value == null) report.delete() else report.writeText(Json.encodeToString(BackupReport.serializer(), value)) }
}

/**
 * Called by Android about once a day, and when a phone hands its apps over to a new one. The ledger leaves the phone only if
 * nobody else can read it: encrypted with the screen lock, or straight to the other phone. The connection to a server stays
 * behind, because it belongs to one phone.
 *
 * On a new phone, what arrives is checked like any export and put in place when the app starts. A ledger that is in use is
 * never replaced.
 */
class LedgerBackupAgent : BackupAgent() {
    private val settings get() = AndroidBackup(this)
    private val outgoing get() = File(filesDir, FOLDER)
    private val incoming get() = File(noBackupFilesDir, "incoming")
    private val database get() = getDatabasePath(LedgerDatabaseOpener.DATABASE_NAME)
    private var receiving = false

    // Sending ----------------------------------------------------------------------------------------------------------

    override fun onFullBackup(data: FullBackupDataOutput) {
        try {
            if (!settings.isOn) {
                // Takes the place of an earlier backup, so that no ledger stays there, and tells a new phone of the choice.
                fullBackupFile(File(outgoing.apply { mkdirs() }, OFF).apply { writeText("") }, data)
                return
            }
            if (!database.exists()) return
            if (!isPrivate(data)) {
                settings.latest = report(BackupReport.Result.NOT_ENCRYPTED)
                return
            }
            val quota = if (Build.VERSION.SDK_INT >= 26) data.quota.takeIf { it > 0 } ?: CLOUD_QUOTA else CLOUD_QUOTA
            val packed = packer().pack(File(outgoing, LEDGER), quota, Instant.now())
            if (packed == null) {
                settings.latest = report(BackupReport.Result.TOO_LARGE) // An earlier backup stays, which is better than none.
                return
            }
            fullBackupFile(packed.ledger, data)
            File(filesDir, THEME).takeIf(File::isFile)?.let { fullBackupFile(it, data) }
            packed.documents.forEach { fullBackupFile(it, data) }
            settings.latest = report(BackupReport.Result.SENT).copy(bytes = packed.bytes, documents = packed.documents.size, of = packed.of)
        } catch (failure: Exception) {
            Log.w(TAG, "The backup was not made", failure)
            settings.latest = report(BackupReport.Result.FAILED)
        } finally {
            outgoing.deleteRecursively()
        }
    }

    override fun onQuotaExceeded(backupDataBytes: Long, quotaBytes: Long) {
        settings.latest = report(BackupReport.Result.TOO_LARGE).copy(bytes = backupDataBytes)
    }

    private fun isPrivate(data: FullBackupDataOutput): Boolean =
        Build.VERSION.SDK_INT >= 28 && data.transportFlags and (FLAG_CLIENT_SIDE_ENCRYPTION_ENABLED or FLAG_DEVICE_TO_DEVICE_TRANSFER) != 0

    private fun report(result: BackupReport.Result) = BackupReport(Iso.instant(Instant.now()), result)

    private fun packer() = BackupPacker(
        folder = File(noBackupFilesDir, "outgoing"), database = database, files = filesDir,
        open = ::AndroidPlainDatabase, script = LedgerDatabaseOpener.scripts(this), hold = ::whileNothingIsSaved,
    )

    /** The app may be running, with the database open. */
    private fun whileNothingIsSaved(action: () -> Unit) {
        val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        SQLiteDatabase.openDatabase(database.path, null, flags).use { db ->
            db.beginTransactionNonExclusive()
            try { action() } finally { db.endTransaction() }
        }
    }

    // Receiving --------------------------------------------------------------------------------------------------------

    override fun onRestoreFile(data: ParcelFileDescriptor, size: Long, destination: File, type: Int, mode: Long, mtime: Long) {
        if (!receiving) incoming.deleteRecursively() // Whatever an earlier one left.
        receiving = true
        val name = destination.canonicalFile.relativeToOrNull(filesDir.canonicalFile)?.path.orEmpty()
        val target = when {
            type != TYPE_FILE -> null
            name == "$FOLDER/$LEDGER" || name == "$FOLDER/$OFF" || name == THEME || BackupPacker.OWN_FILE.matches(name) -> File(incoming, name)
            else -> null
        }
        target?.parentFile?.mkdirs()
        val out = target?.outputStream()
        try {
            // The rest of the pipe belongs to the next file, so this one is read to its end even when nobody wants it.
            val input = FileInputStream(data.fileDescriptor)
            val buffer = ByteArray(64 * 1024)
            var left = size
            while (left > 0) {
                val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (n < 0) break
                out?.write(buffer, 0, n)
                left -= n
            }
        } finally {
            out?.close()
        }
    }

    override fun onRestoreFinished() {
        try {
            if (File(incoming, "$FOLDER/$OFF").exists()) settings.isOn = false
            val ledger = File(incoming, "$FOLDER/$LEDGER")
            if (!ledger.isFile || isInUse()) return
            val app = applicationContext as? ExpensesApp
            // Android may start the app itself for this. Then its own work on the same folder has to finish first.
            if (app != null) runBlocking { app.container.exports.putBack { receive(it, ledger) } }
            else receive(restoreInto(this), ledger)
            File(incoming, THEME).takeIf(File::isFile)?.copyTo(File(filesDir, THEME), overwrite = true)
        } catch (failure: Exception) {
            Log.w(TAG, "The backup could not be used", failure)
        } finally {
            incoming.deleteRecursively()
        }
    }

    private fun receive(restore: LedgerRestore, ledger: File) {
        val files = AttachmentStore(this, IdGenerator.Uuid)
        ledger.inputStream().use { input ->
            restore.read(input, { LedgerDatabaseOpener.driver(this, it.path) }, files::makeThumbnail, loose = incoming) { _, _ -> }
        }
        restore.accept() // The next start of the app puts it in place.
    }

    private fun isInUse(): Boolean = database.exists() && AndroidPlainDatabase(database, keepJournal = true).use {
        it.column("SELECT 1 FROM financial_transaction LIMIT 1").isNotEmpty()
    }

    /** For apps that back up single values. This one does not. */
    override fun onBackup(old: ParcelFileDescriptor?, data: BackupDataOutput?, new: ParcelFileDescriptor?) = Unit
    override fun onRestore(data: BackupDataInput?, version: Int, new: ParcelFileDescriptor?) = Unit

    companion object {
        private const val TAG = "LedgerBackup"
        private const val FOLDER = "android-backup"
        private const val LEDGER = "ledger.zip"
        private const val OFF = "off"
        private const val THEME = "datastore/settings.preferences_pb"

        /** What Google keeps for each app. */
        private const val CLOUD_QUOTA = 25L shl 20

        fun restoreInto(context: Context) = LedgerRestore(
            File(context.noBackupFilesDir, "restore"), context.getDatabasePath(LedgerDatabaseOpener.DATABASE_NAME), context.filesDir,
        )
    }
}
