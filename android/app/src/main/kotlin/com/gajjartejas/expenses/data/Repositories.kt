package com.gajjartejas.expenses.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.cash.sqldelight.db.SqlDriver
import com.gajjartejas.expenses.core.time.Clock
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.theme.ThemeMode
import com.gajjartejas.expenses.db.LedgerDb
import com.gajjartejas.expenses.ledger.LedgerError
import com.gajjartejas.expenses.ledger.LedgerWriter
import com.gajjartejas.expenses.ledger.RecordsWriter
import com.gajjartejas.expenses.ledger.SharedSetting
import com.gajjartejas.expenses.reporting.ActivityFilter
import com.gajjartejas.expenses.reporting.ReportContext
import com.gajjartejas.expenses.reporting.SpendingEngine
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val reportingCurrency: String = "INR",
    val reportingZone: String = ZoneId.systemDefault().id,
) {
    val zone: ZoneId get() = runCatching { ZoneId.of(reportingZone) }.getOrDefault(ZoneId.systemDefault())
}

private val Context.settingsStore by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context, scope: CoroutineScope) {
    private object Keys {
        val theme = stringPreferencesKey("theme_mode")
        val dynamic = booleanPreferencesKey("dynamic_color")

        /** Kept here before settings that change totals moved into the ledger, where they sync. */
        val oldCurrency = stringPreferencesKey("reporting_currency")
        val oldZone = stringPreferencesKey("reporting_zone")
    }

    private val shared = MutableStateFlow<Pair<String, String>?>(null)

    val settings: StateFlow<AppSettings> = combine(context.settingsStore.data, shared) { p: Preferences, ledger ->
            AppSettings(
                themeMode = p[Keys.theme]?.let { v -> ThemeMode.entries.firstOrNull { it.name == v } } ?: ThemeMode.SYSTEM,
                dynamicColor = p[Keys.dynamic] ?: false,
                reportingCurrency = ledger?.first ?: p[Keys.oldCurrency] ?: "INR",
                reportingZone = ledger?.second ?: p[Keys.oldZone] ?: ZoneId.systemDefault().id,
            )
        }
        .stateIn(scope, SharingStarted.Eagerly, AppSettings())

    suspend fun setTheme(mode: ThemeMode) = context.settingsStore.edit { it[Keys.theme] = mode.name }
    suspend fun setDynamicColor(enabled: Boolean) = context.settingsStore.edit { it[Keys.dynamic] = enabled }

    /** Follows the reporting currency and time zone stored in the ledger. */
    fun follow(snapshot: LedgerSnapshot) { shared.value = snapshot.reportingCurrency to snapshot.reportingZone.id }

    /** Moves a currency or time zone chosen before version 3 into the ledger, once. */
    suspend fun moveIntoLedger(ledger: LedgerRepository) {
        val stored = context.settingsStore.data.first()
        val currency = stored[Keys.oldCurrency]
        val zone = stored[Keys.oldZone]
        if (currency == null && zone == null) return
        ledger.records {
            currency?.let { saveSetting(SharedSetting.CURRENCY, it) }
            zone?.let { saveSetting(SharedSetting.ZONE, it) }
        }.onSuccess {
            context.settingsStore.edit { it.remove(Keys.oldCurrency); it.remove(Keys.oldZone) }
        }
    }
}

/** The active From/To range and filters, shared by Home, Expenses, Analytics and Filter expenses. */
class ReportingState(clock: Clock, zone: () -> ZoneId) {
    private val _range = MutableStateFlow(DateRange.monthOf(LedgerDates.localDate(clock.now(), zone())))
    val range: StateFlow<DateRange> = _range.asStateFlow()

    private val _filter = MutableStateFlow(ActivityFilter())
    val filter: StateFlow<ActivityFilter> = _filter.asStateFlow()

    fun setRange(range: DateRange) { _range.value = range }
    fun setFilter(filter: ActivityFilter) { _filter.value = filter }
    fun updateFilter(transform: (ActivityFilter) -> ActivityFilter) = _filter.update(transform)
}

/**
 * Owns the database and publishes a fresh [LedgerSnapshot] after every successful write.
 * All writes go through [write], so screens never see a half-applied change.
 */
class LedgerRepository(
    db: LedgerDb,
    driver: SqlDriver,
    val writer: LedgerWriter,
    private val scope: CoroutineScope,
) {
    private val loader = LedgerSnapshotLoader(db, driver, workers = 4)
    val audit = AuditLog(driver)
    private val version = MutableStateFlow(0L)
    private val _saved = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Emits after each change made on this device, but not for changes that sync brought. */
    val saved: SharedFlow<Unit> = _saved.asSharedFlow()

    val snapshot: StateFlow<LedgerSnapshot?> = version
        .runningFold(null as LedgerSnapshot?) { last, _ -> withContext(Dispatchers.IO) { if (last == null) loader.load() else loader.update(last) } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** On a new phone the built-in categories have to be there before anything can use them. */
    private val prepared = scope.launch(Dispatchers.IO) {
        writer.records.ensureDefaults()
        version.update { it + 1 }
    }

    /** Runs a ledger write off the main thread. Failures roll back and come back as a user-facing message. */
    suspend fun <T> write(block: LedgerWriter.() -> T): Result<T> {
        prepared.join()
        val result = withContext(Dispatchers.IO) { runCatching { writer.block() } }
        if (result.isSuccess) {
            version.update { it + 1 }
            _saved.tryEmit(Unit)
        }
        return result
    }

    suspend fun <T> records(block: RecordsWriter.() -> T): Result<T> = write { records.block() }

    fun refresh() = version.update { it + 1 }
}

/** Turns each snapshot, with its reporting currency and time zone, into the engine every screen reads. */
fun engineFlow(ledger: LedgerRepository, scope: CoroutineScope): StateFlow<SpendingEngine?> =
    ledger.snapshot.filterNotNull().map { SpendingEngine(it, ReportContext(it.reportingCurrency, it.reportingZone)) }
        .stateIn(scope, SharingStarted.Eagerly, null)

/** Turns a failed write into text for the user. */
fun Throwable.userMessage(): String = when (this) {
    is LedgerError -> message ?: "That change could not be saved"
    is SQLiteConstraintException -> when {
        message?.contains("final four card digits") == true -> "Enter the final four card digits only"
        message?.contains("Cashback must link to a purchase") == true -> "Cashback must link to a purchase"
        message?.contains("Reversal link requires a reversal") == true -> "Only a reversal can use that link"
        message?.contains("UNIQUE") == true -> "That record already exists"
        message?.contains("FOREIGN KEY") == true -> "A related record is missing"
        else -> "The change breaks a ledger rule and was not saved"
    }
    else -> message ?: "Something went wrong"
}
