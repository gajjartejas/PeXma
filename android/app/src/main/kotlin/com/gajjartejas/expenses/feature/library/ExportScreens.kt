package com.gajjartejas.expenses.feature.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.DateField
import com.gajjartejas.expenses.core.ui.components.ErrorBanner
import com.gajjartejas.expenses.core.ui.components.FormScaffold
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.PairedFields
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.SummaryCard
import com.gajjartejas.expenses.core.ui.components.SwitchRow
import com.gajjartejas.expenses.data.export.BackupReport
import com.gajjartejas.expenses.data.export.ExportState
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberRange
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.today
import com.gajjartejas.expenses.navigation.SyncRoute
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId

internal enum class ExportPeriod(val label: String) {
    ALL("All time"), MONTH("This month"), LAST_MONTH("Last month"), YEAR("This financial year"), CUSTOM("Custom");

    /** The dates of this choice, or null for everything. */
    fun range(today: LocalDate, from: LocalDate, to: LocalDate): DateRange? = when (this) {
        ALL -> null
        MONTH -> DateRange.monthOf(today)
        LAST_MONTH -> DateRange.monthOf(today.minusMonths(1))
        YEAR -> LocalDate.of(today.minusMonths(3).year, Month.APRIL, 1).let { DateRange(it, it.plusYears(1).minusDays(1)) } // April to March
        CUSTOM -> DateRange(from, to)
    }
}

/** Saves the ledger and its documents as one ZIP file, for all time or a period, and brings a full one back. */
@Composable
fun ExportScreen(nav: NavController) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val exports = container.exports
    val state by exports.state.collectAsStateWithLifecycle()
    val connection by container.sync.connection.collectAsStateWithLifecycle()
    val shownRange = rememberRange()
    var choice by rememberSaveable { mutableStateOf(ExportPeriod.ALL) }
    var from by rememberSaveable { mutableStateOf(shownRange.from) }
    var to by rememberSaveable { mutableStateOf(shownRange.to) }
    var withDocuments by rememberSaveable { mutableStateOf(true) }
    if (engine == null) { Loading(); return }
    val zone = engine.context.zone
    val valid = choice != ExportPeriod.CUSTOM || !from.isAfter(to)
    val period = if (valid) choice.range(today(), from, to) else null
    val estimate = rememberReport(engine.snapshot.events.size, engine, period, withDocuments) { exports.estimate(engine, period, withDocuments) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { place ->
        if (place != null) exports.export(place, period, withDocuments)
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file -> if (file != null) exports.check(file) }
    val working = state as? ExportState.Working
    val server = connection?.server.orEmpty()

    FormScaffold(
        title = "Export and restore",
        context = "One ZIP file with spreadsheets, your documents and a database",
        longTitle = true,
        onBack = { nav.popBackStack() },
        bottomBar = {
            BottomActionBar {
                if (working != null) SecondaryButton("Stop", exports::stop, Modifier.weight(1f))
                else PrimaryButton("Export", { exports.dismiss(); save.launch(exports.fileName(period, zone)) }, Modifier.weight(1f), enabled = valid, icon = Icons.Outlined.SaveAlt)
            }
        },
    ) {
        when (val now = state) {
            is ExportState.Working -> Working(now)
            is ExportState.Finished -> InfoBanner(now.message, icon = Icons.Outlined.CheckCircle)
            is ExportState.Failed -> ErrorBanner(now.message)
            else -> Unit
        }
        if (working != null) return@FormScaffold
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Period", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChoiceChips(ExportPeriod.entries, setOf(choice), { it.label }, { choice = it })
        }
        if (choice == ExportPeriod.CUSTOM) {
            PairedFields {
                DateField("From", from, { from = it }, Modifier.weight(1f))
                DateField("To", to, { to = it }, Modifier.weight(1f), error = if (valid) null else "Before From")
            }
        }
        RowGroup { SwitchRow("Include documents", withDocuments, { withDocuments = it }, subtitle = "Receipts, photos and PDFs", icon = Icons.Outlined.AttachFile) }
        if (valid) SummaryCard {
            Text(period?.let(LedgerDates::range) ?: "All time", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(estimate?.let { plural(it.transactions, "transaction") } ?: "Counting…", style = MaterialTheme.typography.titleLarge)
            Text(
                estimate?.let { listOfNotNull(plural(it.documents, "document").takeIf { withDocuments }, "about ${formatSize(it.bytes)}").joinToString(" · ") }.orEmpty(),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (period != null) InfoBanner("An export of a period is for reading. To be able to restore your ledger, export all time.", icon = Icons.Outlined.SettingsBackupRestore)
        InfoBanner("The file is not encrypted. Anyone who can open it can read it, so keep it somewhere private.", icon = Icons.Outlined.LockOpen)

        SectionHeader("Automatic backup")
        PhoneBackup(zone)

        SectionHeader("Restore")
        Text(
            "Brings back a ledger from an export of all time, made by this app or your web app. It replaces everything now in this app.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (server.isEmpty()) {
            SecondaryButton("Choose an export", { exports.dismiss(); open.launch(ZIP_TYPES) }, Modifier.fillMaxWidth(), icon = Icons.Outlined.SettingsBackupRestore)
        } else {
            InfoBanner("This phone syncs with ${syncHost(server)}. Disconnect it before you restore, so that the two ledgers do not mix.", icon = Icons.Outlined.Sync)
            SecondaryButton("Open Sync", { nav.navigate(SyncRoute) }, Modifier.fillMaxWidth())
        }
    }

    (state as? ExportState.ReadyToRestore)?.let { ready ->
        val (manifest, transactions, documents) = ready.preview
        val made = runCatching { LedgerDates.dateTime(Iso.parseInstant(manifest.createdAt), zone) }.getOrNull()
        val here = engine.snapshot.run { "${plural(events.count { it.isLive }, "transaction")} and ${plural(attachments.size, "document")}" }
        val absent = documents - manifest.documents.size
        ConfirmDialog(
            title = "Replace your ledger?",
            body = "This export${made?.let { " from $it" }.orEmpty()} holds ${plural(transactions, "transaction")} and ${plural(documents, "document")}.\n\n" +
                (if (absent > 0) "The files of ${if (absent == documents) "the documents" else "$absent of the documents"} are not in it, so those cannot be opened afterwards.\n\n" else "") +
                "It replaces the $here now in this app. That cannot be undone, so export them first if you still need them. The app then starts again.",
            confirmText = "Replace and restart", onConfirm = exports::acceptRestore, onDismiss = exports::dismiss,
        )
    }
}

/** The backup that Android makes by itself, which can be switched off. */
@Composable
private fun PhoneBackup(zone: ZoneId) {
    val backup = LocalAppContainer.current.backup
    var on by remember { mutableStateOf(backup.isOn) }
    val latest = remember { backup.latest }
    RowGroup {
        SwitchRow(
            "Back up with Android", on, { on = it; backup.isOn = it }, icon = Icons.Outlined.Backup,
            subtitle = if (on) "About once a day, to your Google account" else "Off. The next backup removes your ledger from your Google account.",
        )
    }
    if (!on) return
    val time = latest?.let { runCatching { LedgerDates.dateTime(Iso.parseInstant(it.at), zone) }.getOrNull() }
    when (latest?.result) {
        BackupReport.Result.SENT -> InfoBanner(
            "Last backup $time, ${formatSize(latest.bytes)}, with " + when {
                latest.of == 0 -> "your ledger."
                latest.documents == 0 -> "your ledger only. The documents do not fit in the 25 MB that Android allows."
                latest.documents == latest.of -> "your ledger and ${plural(latest.of, "document")}."
                else -> "your ledger and ${latest.documents} of ${plural(latest.of, "document")}. The others do not fit in the 25 MB that Android allows."
            },
            icon = Icons.Outlined.CheckCircle,
        )
        BackupReport.Result.NOT_ENCRYPTED -> ErrorBanner("No backup was made on $time, because Android could not encrypt it. Set a screen lock on this phone.")
        BackupReport.Result.TOO_LARGE -> ErrorBanner("The backup of $time was larger than the 25 MB that Android allows. Export your ledger instead.")
        BackupReport.Result.FAILED -> ErrorBanner("The backup of $time did not work. Android tries again tomorrow.")
        null -> Unit
    }
    Text(
        "Android makes it while the phone charges, is idle and is on Wi-Fi, and encrypts it with your screen lock. The ledger comes back when you install " +
            "this app on a phone with the same Google account. Backup has to be on in the settings of the phone.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Some file apps report a ZIP under another name. */
private val ZIP_TYPES = arrayOf("application/zip", "application/x-zip-compressed", "application/x-zip", "application/octet-stream")

@Composable
private fun Working(state: ExportState.Working) {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    SummaryCard {
        Text(state.title, style = MaterialTheme.typography.titleMedium)
        val fraction = state.fraction
        if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
        Text("Keep the app open until this is done.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Tells once how a restore went, after the app started again. */
@Composable
fun RestoreNotice() {
    val exports = LocalAppContainer.current.exports
    val notice by exports.notice.collectAsStateWithLifecycle()
    notice?.let {
        AlertDialog(
            onDismissRequest = exports::noticed, title = { Text("Restore") }, text = { Text(it) },
            confirmButton = { TextButton(onClick = exports::noticed) { Text("OK") } },
        )
    }
}
