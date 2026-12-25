package com.gajjartejas.expenses.data.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.OsConstants
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.gajjartejas.expenses.core.db.LedgerDatabaseOpener
import com.gajjartejas.expenses.core.model.AttachmentRecord
import com.gajjartejas.expenses.core.time.Clock
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.data.AttachmentStore
import com.gajjartejas.expenses.data.LedgerRepository
import com.gajjartejas.expenses.db.LedgerDb
import com.gajjartejas.expenses.reporting.SpendingEngine
import java.io.File
import java.io.IOException
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the export screen shows. The work goes on when the screen closes, as long as the app keeps running. */
sealed interface ExportState {
    data object Idle : ExportState

    /** [fraction] is null while the length is unknown. */
    data class Working(val title: String, val fraction: Float?) : ExportState
    data class Finished(val message: String) : ExportState
    data class Failed(val message: String) : ExportState

    /** An export was checked and waits for a yes. */
    data class ReadyToRestore(val preview: RestorePreview) : ExportState
}

/** What an export would hold, to show before making it. */
data class ExportEstimate(val transactions: Int, val documents: Int, val bytes: Long)

/** Makes exports and restores them, one at a time. */
class ExportManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val ledger: LedgerRepository,
    db: LedgerDb,
    driver: SqlDriver,
    private val engine: StateFlow<SpendingEngine?>,
    private val files: AttachmentStore,
    private val clock: Clock,
    private val restore: LedgerRestore,
    /** How the restore went that this start of the app finished, if there was one. */
    outcome: LedgerRestore.Outcome,
    /** Whether this phone syncs with a server. */
    private val isConnected: () -> Boolean,
) {
    private val folder = File(context.noBackupFilesDir, "export")
    private val export = LedgerExport(
        folder, context.getDatabasePath(LedgerDatabaseOpener.DATABASE_NAME), db,
        lastChange = { driver.executeQuery(null, "SELECT max(seq) FROM sync_change", { QueryResult.Value(if (it.next().value) it.getLong(0) else null) }, 0).value ?: 0 },
        script = LedgerDatabaseOpener.scripts(context), open = ::AndroidPlainDatabase, file = ::stored,
    )
    private val lock = Mutex()
    private var job: Job? = null

    private val _state = MutableStateFlow<ExportState>(ExportState.Idle)
    val state: StateFlow<ExportState> = _state.asStateFlow()

    /** Something to tell when the app opens after a restore. */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val tidied = scope.launch(Dispatchers.IO) {
        lock.withLock {
            folder.deleteRecursively() // Whatever an export left that Android stopped.
            when (outcome) {
                LedgerRestore.Outcome.NONE -> restore.discard()
                LedgerRestore.Outcome.RESTORED -> {
                    val shown = ledger.snapshot.filterNotNull().first()
                    restore.confirm()
                    _notice.value = "Your ledger is back, with ${count(shown.events.count { it.isLive }, "transaction")} and ${count(shown.attachments.size, "document")}."
                }
                LedgerRestore.Outcome.FAILED -> {
                    restore.discard()
                    _notice.value = "The restored ledger could not be used on this phone, so your previous one is back. Nothing was lost."
                }
            }
        }
    }

    /** Lets a backup that Android brought prepare a restore, when nothing else is using the same folder. */
    suspend fun putBack(read: (LedgerRestore) -> Unit) {
        tidied.join()
        lock.withLock { read(restore) }
    }

    fun noticed() { _notice.value = null }

    private fun stored(record: AttachmentRecord) = files.file(record.localPath)

    fun estimate(engine: SpendingEngine, period: DateRange?, withDocuments: Boolean): ExportEstimate {
        val contents = ExportContents(engine.snapshot, period, engine.context.zone)
        val transactions = contents.events.count { it.isLive }
        val documents = if (withDocuments) contents.documents.keys.map(::stored).filter(File::isFile).map(File::length) else emptyList()
        return ExportEstimate(transactions, documents.size, BYTES_ALWAYS + transactions * BYTES_PER_TRANSACTION + documents.sum())
    }

    fun fileName(period: DateRange?, zone: ZoneId): String =
        if (period == null) "expenses-everything-${clock.now().atZone(zone).toLocalDate()}.zip" else "expenses-${period.from}-to-${period.to}.zip"

    /** Writes a ZIP to a place that the user picked. */
    fun export(target: Uri, period: DateRange?, withDocuments: Boolean) = work("Making the export") { progress ->
        try {
            val out = context.contentResolver.openOutputStream(target, "wt") ?: throw ExportError("That place cannot be written to. Choose another one.")
            val made = out.use { export.write(it, engine::value, period, withDocuments, clock.now(), progress) }
            val missing = made.missingFiles.size
            ExportState.Finished(
                "Export saved, with ${count(made.transactions, "transaction")} and ${count(made.documents.size, "document")}." +
                    if (missing > 0) " ${count(missing, "document")} could not be included, because the file is not on this phone." else "",
            )
        } catch (failure: Throwable) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) } // Part of a ZIP is no use.
            throw failure
        }
    }

    /** Unpacks and checks an export. Nothing in the ledger changes until [acceptRestore]. */
    fun check(source: Uri) = work("Checking the export") { progress ->
        if (isConnected()) throw ExportError("Disconnect this phone from your server first.")
        val input = context.contentResolver.openInputStream(source) ?: throw ExportError("That file cannot be read.")
        ExportState.ReadyToRestore(input.use { restore.read(it, { file -> LedgerDatabaseOpener.driver(context, file.path) }, files::makeThumbnail, progress = progress) })
    }

    private fun work(title: String, block: (Progress) -> ExportState) {
        if (_state.value is ExportState.Working) return
        _state.value = ExportState.Working(title, null)
        job = scope.launch(Dispatchers.IO) {
            _state.value = lock.withLock {
                val running = coroutineContext.job
                try {
                    block { done, of ->
                        running.ensureActive()
                        _state.value = ExportState.Working(title, if (of > 0) (done.toDouble() / of).toFloat() else null)
                    }
                } catch (_: CancellationException) {
                    ExportState.Idle
                } catch (failure: ExportError) {
                    ExportState.Failed(failure.message.orEmpty())
                } catch (failure: IOException) {
                    val full = generateSequence<Throwable>(failure) { it.cause }.any { it is ErrnoException && it.errno == OsConstants.ENOSPC }
                    ExportState.Failed(if (full) "There is not enough free space for that." else "The file could not be read or written: ${failure.message}")
                } catch (failure: Exception) {
                    ExportState.Failed("That did not work: ${failure.message}")
                }
            }
        }
    }

    fun stop() { job?.cancel() }

    /** Leaves a message, or an export that was checked but is not wanted. */
    fun dismiss() {
        val was = _state.value
        if (was is ExportState.Working) return
        _state.value = ExportState.Idle
        if (was is ExportState.ReadyToRestore) scope.launch(Dispatchers.IO) { lock.withLock { restore.discard() } }
    }

    /** Replaces the ledger with the export that was checked, by starting the app again. */
    fun acceptRestore() {
        if (_state.value !is ExportState.ReadyToRestore) return
        if (isConnected()) {
            dismiss()
            _state.value = ExportState.Failed("Disconnect this phone from your server first.")
            return
        }
        restore.accept()
        val start = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)?.component)
        context.startActivity(Intent.makeRestartActivityTask(start))
        Runtime.getRuntime().exit(0)
    }

    private fun count(n: Int, what: String) = "$n $what${if (n == 1) "" else "s"}"

    private companion object {
        /** The compressed database and spreadsheets take about this much for each transaction, on top of what is always there. */
        const val BYTES_PER_TRANSACTION = 700L
        const val BYTES_ALWAYS = 30_000L
    }
}
