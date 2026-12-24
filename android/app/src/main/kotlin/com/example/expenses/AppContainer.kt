package com.example.expenses

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import com.example.expenses.core.db.LedgerDatabaseOpener
import com.example.expenses.core.time.Clock
import com.example.expenses.data.AttachmentStore
import com.example.expenses.data.LedgerRepository
import com.example.expenses.data.ReportingState
import com.example.expenses.data.SettingsRepository
import com.example.expenses.data.engineFlow
import com.example.expenses.data.sync.SyncManager
import com.example.expenses.db.LedgerDb
import com.example.expenses.ledger.IdGenerator
import com.example.expenses.ledger.LedgerWriter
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
    private val driver = LedgerDatabaseOpener.driver(appContext)
    private val db = LedgerDb(driver)
    private val writer = LedgerWriter(db, clock, ids) { settings.settings.value.reportingCurrency }
    val ledger = LedgerRepository(db, writer, scope)
    val engine = engineFlow(ledger, scope)
    val reporting = ReportingState(clock) { settings.settings.value.zone }
    val files = AttachmentStore(appContext, ids)
    val sync = SyncManager(appContext, scope, ledger, db, driver, files, clock)

    init {
        scope.launch { ledger.snapshot.filterNotNull().collect(settings::follow) }
        scope.launch { settings.moveIntoLedger(ledger) }
    }

    fun newId(): String = ids.next()
}

val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }
