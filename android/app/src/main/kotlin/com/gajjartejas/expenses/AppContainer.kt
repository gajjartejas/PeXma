package com.gajjartejas.expenses

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import com.gajjartejas.expenses.core.db.LedgerDatabaseOpener
import com.gajjartejas.expenses.core.time.Clock
import com.gajjartejas.expenses.data.AttachmentStore
import com.gajjartejas.expenses.data.LedgerRepository
import com.gajjartejas.expenses.data.ReportingState
import com.gajjartejas.expenses.data.SettingsRepository
import com.gajjartejas.expenses.data.engineFlow
import com.gajjartejas.expenses.data.export.ExportManager
import com.gajjartejas.expenses.data.export.LedgerRestore
import com.gajjartejas.expenses.data.sync.SyncManager
import com.gajjartejas.expenses.db.LedgerDb
import com.gajjartejas.expenses.ledger.IdGenerator
import com.gajjartejas.expenses.ledger.LedgerWriter
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** Hand-written dependency container, created once in [ExpensesApp]. */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val clock: Clock = Clock.System
    val ids: IdGenerator = IdGenerator.Uuid

    val settings = SettingsRepository(appContext, scope)
    private val restore = LedgerRestore(File(appContext.noBackupFilesDir, "restore"), appContext.getDatabasePath(LedgerDatabaseOpener.DATABASE_NAME), appContext.filesDir)

    /** Puts a restored ledger in place, before anything opens the database. */
    private val restored = restore.atStart {
        LedgerDatabaseOpener.openHelper(appContext).use { it.writableDatabase.query("SELECT count(*) FROM payment_source").use { rows -> check(rows.moveToFirst()) } }
    }
    private val driver = LedgerDatabaseOpener.driver(appContext)
    private val db = LedgerDb(driver)
    private val writer = LedgerWriter(db, clock, ids) { settings.settings.value.reportingCurrency }
    val ledger = LedgerRepository(db, driver, writer, scope)
    val engine = engineFlow(ledger, scope)
    val reporting = ReportingState(clock) { settings.settings.value.zone }
    val files = AttachmentStore(appContext, ids)
    val sync = SyncManager(appContext, scope, ledger, db, driver, files, clock)
    val exports = ExportManager(appContext, scope, ledger, db, driver, engine, files, clock, restore, restored) { !sync.connection.value?.server.isNullOrEmpty() }

    init {
        scope.launch { ledger.snapshot.filterNotNull().collect(settings::follow) }
        scope.launch { settings.moveIntoLedger(ledger) }
    }

    fun newId(): String = ids.next()
}

val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }
