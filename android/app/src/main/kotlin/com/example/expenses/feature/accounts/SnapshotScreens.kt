package com.example.expenses.feature.accounts

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import com.example.expenses.LocalAppContainer
import com.example.expenses.core.model.BalanceSnapshot
import com.example.expenses.core.model.PaymentSource
import com.example.expenses.core.money.MoneyParser
import com.example.expenses.core.money.SignStyle
import com.example.expenses.core.time.LedgerDates
import com.example.expenses.core.ui.components.AmountField
import com.example.expenses.core.ui.components.AmountTone
import com.example.expenses.core.ui.components.BottomActionBar
import com.example.expenses.core.ui.components.DateField
import com.example.expenses.core.ui.components.DetailRow
import com.example.expenses.core.ui.components.EmptyState
import com.example.expenses.core.ui.components.FormScaffold
import com.example.expenses.core.ui.components.GroupDivider
import com.example.expenses.core.ui.components.InfoBanner
import com.example.expenses.core.ui.components.LedgerRow
import com.example.expenses.core.ui.components.LedgerScaffold
import com.example.expenses.core.ui.components.LedgerTextField
import com.example.expenses.core.ui.components.Loading
import com.example.expenses.core.ui.components.PrimaryButton
import com.example.expenses.core.ui.components.RowGroup
import com.example.expenses.core.ui.components.SectionHeader
import com.example.expenses.core.ui.components.SummaryCard
import com.example.expenses.core.ui.components.money
import com.example.expenses.core.ui.theme.LedgerTheme
import com.example.expenses.data.LedgerSnapshot
import com.example.expenses.feature.common.rememberEngine
import com.example.expenses.feature.common.rememberSettings
import com.example.expenses.feature.common.rememberStableId
import com.example.expenses.feature.common.rememberSubmitter
import com.example.expenses.feature.common.today
import com.example.expenses.ledger.SnapshotDraft
import com.example.expenses.navigation.RecordSnapshotRoute
import java.time.Instant

private data class SnapshotCheck(val snapshot: BalanceSnapshot, val ledgerMinor: Long) {
    val differenceMinor get() = snapshot.balanceMinor - ledgerMinor
    val matches get() = differenceMinor == 0L
}

/** “Matches ledger” or “Differs by ₹X”, with the direction spelled out for screen readers. */
private fun differenceText(differenceMinor: Long, currency: String): String =
    if (differenceMinor == 0L) "Matches ledger" else "Differs by ${money(kotlin.math.abs(differenceMinor), currency)}"

private fun differenceDetail(differenceMinor: Long, currency: String): String = when {
    differenceMinor > 0 -> "observed is ${money(differenceMinor, currency)} higher than the ledger"
    differenceMinor < 0 -> "observed is ${money(-differenceMinor, currency)} lower than the ledger"
    else -> "matches the ledger"
}

@Composable
private fun MissingSource(nav: NavController, title: String) {
    LedgerScaffold(title = title, onBack = { nav.popBackStack() }) {
        item { EmptyState(Icons.Outlined.AccountBalanceWallet, "Account not found", "This payment source no longer exists.") }
    }
}

// -------------------------------------------------------------------------------------------------
// 38 · Balance snapshots

/** 38 · Balance snapshots: observed balances compared with the posted ledger as of each snapshot. */
@Composable
fun SnapshotsScreen(nav: NavController, sourceId: String) {
    val engine = rememberEngine()
    val settings = rememberSettings()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val source = snapshot.sourceById[sourceId] ?: run { MissingSource(nav, "Balance snapshots"); return }
    val checks = remember(snapshot, source) {
        snapshot.snapshots.filter { it.sourceId == source.id }
            .sortedWith(compareByDescending<BalanceSnapshot> { it.snapshotDate }.thenBy { it.id })
            .map { SnapshotCheck(it, snapshot.postedBalanceAsOf(source, it.snapshotDate)) }
    }
    val colors = LedgerTheme.colors

    LedgerScaffold(
        title = "Balance snapshots",
        context = "${source.displayName} · observed balances against the posted ledger",
        onBack = { nav.popBackStack() },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { nav.navigate(RecordSnapshotRoute(source.id)) },
                icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                text = { Text("Add snapshot") },
            )
        },
    ) {
        item(key = "summary") {
            SummaryCard {
                Text("Posted ${source.balanceLabel.lowercase()} now", style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
                Text(money(snapshot.balanceOf(source.id), source.currency), style = MaterialTheme.typography.displaySmall, color = colors.onSummarySurface)
                checks.firstOrNull()?.let { latest ->
                    Text(
                        "Latest snapshot ${LedgerDates.day(LedgerDates.localDate(latest.snapshot.snapshotDate, settings.zone))}: ${differenceText(latest.differenceMinor, source.currency).replaceFirstChar { it.lowercase() }}",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSummarySurfaceVariant,
                    )
                }
            }
        }
        item(key = "note") {
            InfoBanner("Each snapshot is compared with the opening balance plus posted entries up to that moment. Snapshots never change the balance.", icon = Icons.Outlined.Info)
        }
        if (checks.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Icons.Outlined.History,
                    "No snapshots yet",
                    "Record the balance shown on a statement or banking app to check it against the ledger.",
                ) { PrimaryButton("Add snapshot", onClick = { nav.navigate(RecordSnapshotRoute(source.id)) }) }
            }
        } else {
            item(key = "list-h") { SectionHeader("Snapshots") }
            item(key = "list") {
                RowGroup {
                    checks.forEachIndexed { i, check ->
                        if (i > 0) GroupDivider()
                        SnapshotRow(source, check, settings.zone)
                    }
                }
            }
        }
    }
}

@Composable
private fun SnapshotRow(source: PaymentSource, check: SnapshotCheck, zone: java.time.ZoneId) {
    val colors = LedgerTheme.colors
    val currency = check.snapshot.currency
    val time = LedgerDates.dateTime(check.snapshot.snapshotDate, zone)
    val subtitle = listOfNotNull("Ledger then ${money(check.ledgerMinor, source.currency)}", check.snapshot.description).joinToString(" · ")
    LedgerRow(
        title = time,
        subtitle = subtitle,
        icon = if (check.matches) Icons.Outlined.CheckCircle else Icons.Outlined.ReportProblem,
        iconContainer = if (check.matches) colors.creditContainer else MaterialTheme.colorScheme.errorContainer,
        iconTint = if (check.matches) colors.credit else MaterialTheme.colorScheme.onErrorContainer,
        amount = money(check.snapshot.balanceMinor, currency),
        amountTone = AmountTone.NEUTRAL,
        amountLabel = differenceText(check.differenceMinor, currency),
        accessibilityLabel = "$time, observed ${source.balanceLabel.lowercase()} ${money(check.snapshot.balanceMinor, currency, SignStyle.NEGATIVE_ONLY)}, " +
            "ledger then ${money(check.ledgerMinor, source.currency)}, ${differenceDetail(check.differenceMinor, currency)}",
    )
}

// -------------------------------------------------------------------------------------------------
// 39 · Record snapshot

/** 39 · Record snapshot: an observed balance for reconciliation. Creates no payment or adjustment. */
@Composable
fun RecordSnapshotScreen(nav: NavController, sourceId: String) {
    val engine = rememberEngine()
    if (engine == null) { Loading(); return }
    val source = engine.snapshot.sourceById[sourceId] ?: run { MissingSource(nav, "Record snapshot"); return }
    RecordSnapshotForm(nav, engine.snapshot, source)
}

@Composable
private fun RecordSnapshotForm(nav: NavController, snapshot: LedgerSnapshot, source: PaymentSource) {
    val container = LocalAppContainer.current
    val settings = rememberSettings()
    val submitter = rememberSubmitter()
    val id = rememberStableId()
    val todayDate = today()
    var balanceText by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf(todayDate) }
    var note by rememberSaveable { mutableStateOf("") }
    var attempted by rememberSaveable { mutableStateOf(false) }
    val parsed = MoneyParser.parse(balanceText, source.currency, allowZero = true, allowNegative = true)

    fun instant(): Instant = LedgerDates.instantFor(date, settings.zone, container.clock.now())

    fun save() {
        attempted = true
        val minor = parsed.okMinor ?: return
        val draft = SnapshotDraft(id = id, sourceId = source.id, balanceMinor = minor, snapshotInstant = instant(), description = note.trim().ifEmpty { null })
        submitter.run({ ledger.records { addSnapshot(draft) } }) { nav.popBackStack() }
    }

    FormScaffold(
        title = "Record snapshot",
        onBack = { nav.popBackStack() },
        context = "${source.displayName} · ${source.currency}",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton("Save snapshot", onClick = ::save, busy = submitter.busy, modifier = Modifier.weight(1f))
            }
        },
    ) {
        InfoBanner("Recording a snapshot creates no payment or adjustment.", icon = Icons.Outlined.Info)
        AmountField(
            value = balanceText,
            onValueChange = { balanceText = it },
            currency = source.currency,
            label = "Observed ${source.balanceLabel.lowercase()}",
            error = if (attempted) parsed.errorText else null,
            supporting = "In ${source.currency}, fixed to the account. As shown on the statement or app.",
            allowNegative = true,
        )
        DateField("Date", date, { date = it }, selectable = { !it.isAfter(todayDate) })
        LedgerTextField(note, { note = it }, "Note (optional)", supporting = "For example, October statement", singleLine = false, minLines = 2)

        val minor = parsed.okMinor
        val ledgerThen = remember(snapshot, source, date) { snapshot.postedBalanceAsOf(source, instant()) }
        SectionHeader("Compared with the ledger")
        RowGroup {
            DetailRow("Posted ${source.balanceLabel.lowercase()} on ${LedgerDates.day(date)}", money(ledgerThen, source.currency))
            if (minor != null) {
                GroupDivider()
                val diff = minor - ledgerThen
                DetailRow("Result", differenceText(diff, source.currency))
            }
        }
    }
}
