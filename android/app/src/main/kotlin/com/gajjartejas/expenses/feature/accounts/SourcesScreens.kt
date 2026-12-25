package com.gajjartejas.expenses.feature.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.PostAdd
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.gajjartejas.expenses.core.model.PaymentSource
import com.gajjartejas.expenses.core.model.PaymentSourceStatus
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.TransactionStatus
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.model.enumOrNull
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.SignStyle
import com.gajjartejas.expenses.core.ui.LedgerIcons
import com.gajjartejas.expenses.core.ui.components.AddButton
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.DetailRow
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.ErrorBanner
import com.gajjartejas.expenses.core.ui.components.FitText
import com.gajjartejas.expenses.core.ui.components.FormScaffold
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.LongGroup
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.StatusPill
import com.gajjartejas.expenses.core.ui.components.SummaryCard
import com.gajjartejas.expenses.core.ui.components.money
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.feature.common.IconChoice
import com.gajjartejas.expenses.feature.common.IconField
import com.gajjartejas.expenses.feature.common.RecordBadge
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberSettings
import com.gajjartejas.expenses.feature.common.rememberStableId
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.feature.common.returnAddedAccount
import com.gajjartejas.expenses.navigation.AccountDetailsRoute
import com.gajjartejas.expenses.navigation.AddSourceRoute
import com.gajjartejas.expenses.navigation.AttachmentsRoute
import com.gajjartejas.expenses.navigation.EditSourceRoute
import com.gajjartejas.expenses.navigation.ExpenseDetailsRoute
import com.gajjartejas.expenses.navigation.PayCardRoute
import com.gajjartejas.expenses.navigation.PaymentMethodsRoute
import com.gajjartejas.expenses.navigation.RecordTransactionRoute
import com.gajjartejas.expenses.navigation.SnapshotsRoute
import com.gajjartejas.expenses.navigation.TransactionDetailsRoute
import com.gajjartejas.expenses.navigation.TransferRoute

/** Credit cards first, then the other source types in their declared order. */
private val TYPE_ORDER = listOf(PaymentSourceType.CREDIT_CARD) + PaymentSourceType.entries.filter { it != PaymentSourceType.CREDIT_CARD }

private data class CurrencyTotals(val currency: String, val heldMinor: Long, val owedMinor: Long)

private fun LedgerSnapshot.totalsByCurrency(sources: List<PaymentSource>): List<CurrencyTotals> =
    sources.groupBy { it.currency }.map { (currency, list) ->
        CurrencyTotals(
            currency,
            heldMinor = list.filter { !it.isLiability }.sumOf { balanceOf(it.id) },
            owedMinor = list.filter { it.isLiability }.sumOf { balanceOf(it.id) },
        )
    }.sortedBy { it.currency }

// -------------------------------------------------------------------------------------------------
// 22 · Payment sources

/** 22 · Payment sources: balance-owning sources by type with their posted balances. */
@Composable
fun AccountsScreen(nav: NavController) {
    val engine = rememberEngine()
    val settings = rememberSettings()
    var showArchived by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val active = remember(snapshot) { snapshot.sources.filter { !it.isArchived } }
    val archived = remember(snapshot) { snapshot.sources.filter { it.isArchived } }
    val groups = remember(active) { TYPE_ORDER.mapNotNull { type -> active.filter { it.type == type }.takeIf { it.isNotEmpty() }?.let { type to it.sortedBy { s -> s.name.lowercase() } } } }
    val totals = remember(snapshot, active) { snapshot.totalsByCurrency(active) }
    val reporting = settings.reportingCurrency
    val main = totals.firstOrNull { it.currency == reporting } ?: CurrencyTotals(reporting, 0, 0)
    val others = totals.filter { it.currency != reporting }

    LedgerScaffold(
        title = "Payment sources",
        context = "${active.size} ${if (active.size == 1) "source" else "sources"} · posted balances",
        floatingActionButton = {
            AddButton("Add source", onClick = { nav.navigate(AddSourceRoute()) })
        },
    ) {
        item(key = "summary") { SourcesSummary(main, others) }
        item(key = "actions") {
            ActionChips(
                listOf(
                    ChipAction("Payment methods", Icons.Outlined.Payments) { nav.navigate(PaymentMethodsRoute) },
                    ChipAction("Transfer funds", Icons.Outlined.SwapHoriz) { nav.navigate(TransferRoute()) },
                    ChipAction("Pay credit card", Icons.Outlined.CreditCard) { nav.navigate(PayCardRoute()) },
                    ChipAction("Record transaction", Icons.Outlined.PostAdd) { nav.navigate(RecordTransactionRoute()) },
                ),
                Modifier.padding(top = 4.dp),
            )
        }
        if (active.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Icons.Outlined.AccountBalanceWallet,
                    "No payment sources yet",
                    "Add a bank account, card or wallet. Its balance comes from the opening balance and posted entries.",
                ) { PrimaryButton("Add source", onClick = { nav.navigate(AddSourceRoute()) }) }
            }
        }
        groups.forEach { (type, list) ->
            item(key = "h-${type.name}") { SectionHeader(type.pluralLabel) }
            item(key = "g-${type.name}") {
                RowGroup {
                    list.forEachIndexed { i, source ->
                        if (i > 0) GroupDivider()
                        SourceRow(source, snapshot) { nav.navigate(AccountDetailsRoute(source.id)) }
                    }
                }
            }
        }
        if (archived.isNotEmpty()) {
            item(key = "archived-toggle") {
                FilterChip(
                    selected = showArchived,
                    onClick = { showArchived = !showArchived },
                    label = { Text(if (showArchived) "Hide archived" else "Show archived (${archived.size})") },
                    leadingIcon = if (showArchived) ({ Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null,
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            if (showArchived) {
                item(key = "h-archived") { SectionHeader("Archived") }
                item(key = "g-archived") {
                    RowGroup {
                        archived.sortedBy { it.name.lowercase() }.forEachIndexed { i, source ->
                            if (i > 0) GroupDivider()
                            SourceRow(source, snapshot) { nav.navigate(AccountDetailsRoute(source.id)) }
                        }
                    }
                }
                item(key = "archived-note") {
                    InfoBanner("Archived sources keep their posted entries in reports. They are left out of the totals above.", icon = Icons.Outlined.Info)
                }
            }
        }
    }
}

@Composable
private fun SourcesSummary(main: CurrencyTotals, others: List<CurrencyTotals>) {
    val colors = LedgerTheme.colors
    SummaryCard {
        Text("Funds held · ${main.currency}", style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
        FitText(money(main.heldMinor, main.currency), MaterialTheme.typography.displaySmall, color = colors.onSummarySurface)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Amount owed", style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant)
                FitText(money(main.owedMinor, main.currency), MaterialTheme.typography.bodyLarge)
            }
            Column(Modifier.weight(1f)) {
                Text("Held minus owed", style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant)
                FitText(money(main.heldMinor - main.owedMinor, main.currency), MaterialTheme.typography.bodyLarge)
            }
        }
        if (others.isNotEmpty()) {
            Text("Other currencies", style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            others.forEach { t ->
                Text(
                    "${t.currency} · ${money(t.heldMinor, t.currency)} held · ${money(t.owedMinor, t.currency)} owed",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun SourceRow(source: PaymentSource, snapshot: LedgerSnapshot, onClick: () -> Unit) {
    val balance = snapshot.balanceOf(source.id)
    val subtitle = listOfNotNull(
        source.institution,
        source.status.takeIf { it != PaymentSourceStatus.ACTIVE }?.label,
        "Archived".takeIf { source.isArchived },
    ).joinToString(" · ")
    LedgerRow(
        title = source.displayName,
        subtitle = subtitle.ifEmpty { source.type.label },
        leading = { RecordBadge(source.icon, LedgerIcons.source(source.type), snapshot) },
        amount = money(balance, source.currency),
        amountLabel = source.balanceLabel,
        onClick = onClick,
        accessibilityLabel = "${source.displayName}, ${source.balanceLabel} ${money(balance, source.currency, SignStyle.NEGATIVE_ONLY)}${if (subtitle.isNotEmpty()) ", $subtitle" else ""}",
    )
}

// -------------------------------------------------------------------------------------------------
// 23 · Add payment source / 24 · Add credit card

/** 23 · Add payment source, or 24 · Add credit card when [type] is CREDIT_CARD. */
@Composable
fun AddSourceScreen(nav: NavController, type: String?, suggestedName: String? = null, currency: String? = null) {
    val settings = rememberSettings()
    val submitter = rememberSubmitter()
    val id = rememberStableId()
    val initialType = enumOrNull<PaymentSourceType>(type)
    val cardRoute = initialType == PaymentSourceType.CREDIT_CARD
    var fields by rememberSaveable {
        mutableStateOf(SourceFields(name = suggestedName.orEmpty(), type = initialType ?: PaymentSourceType.BANK_ACCOUNT, currency = currency ?: settings.reportingCurrency))
    }
    var icon by rememberSaveable(stateSaver = IconChoice.Saver) { mutableStateOf(IconChoice()) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    val errors = if (attempted) fields.errors(fixedOpening = null) else null

    fun save() {
        attempted = true
        val draft = fields.toDraft(id, fixedOpening = null, icon.toDraft()) ?: return
        submitter.run({ ledger.records { saveSource(draft) } }) { newId ->
            if (!nav.returnAddedAccount(newId, draft.type, draft.currency, usable = draft.status != PaymentSourceStatus.CLOSED)) {
                nav.navigate(AccountDetailsRoute(newId)) { popUpTo<AddSourceRoute> { inclusive = true } }
            }
        }
    }

    FormScaffold(
        title = if (cardRoute) "Add credit card" else "Add payment source",
        onBack = { nav.popBackStack() },
        context = if (cardRoute) "A card tracks the amount owed. Only the last four digits are kept."
        else "The opening balance is the starting point for the ledger balance.",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(if (fields.isCard) "Save card" else "Save source", onClick = ::save, busy = submitter.busy, modifier = Modifier.weight(1f))
            }
        },
    ) {
        SourceFormFields(
            fields = fields,
            onChange = { fields = it },
            icon = { IconField(nav, fields.name.ifBlank { fields.type.label }, icon, { icon = it }, LedgerIcons.source(fields.type)) },
            errors = errors,
            typeOptions = if (cardRoute) null else PaymentSourceType.entries,
            moneyLocked = false,
            showStatus = !cardRoute,
        )
        if (errors?.any == true) {
            ErrorBanner("Check the highlighted fields.")
        }
    }
}

// -------------------------------------------------------------------------------------------------
// 25 · Account details

/** 25 · Account details: posted balance, billing dates and every entry on the source. */
@Composable
fun AccountDetailsScreen(nav: NavController, sourceId: String) {
    val engine = rememberEngine()
    val settings = rememberSettings()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val source = snapshot.sourceById[sourceId]
    if (source == null) {
        LedgerScaffold(title = "Account details", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.AccountBalanceWallet, "Account not found", "This payment source no longer exists.") }
        }
        return
    }
    val balance = snapshot.balanceOf(source.id)
    val (entries, waiting) = rememberReport(snapshot.events.size, snapshot, source.id) {
        snapshot.entriesFor(source.id).let { all -> all to all.filter { it.event.status == TransactionStatus.PENDING } }
    } ?: run { Loading(); return }
    val pending = waiting.sumOf { source.effectOf(it.entry.direction, it.entry.amountMinor) }
    val pendingCount = waiting.size
    val colors = LedgerTheme.colors

    LedgerScaffold(
        title = source.name,
        context = listOfNotNull(source.type.label, source.institution, source.currency, "Archived".takeIf { source.isArchived }).joinToString(" · "),
        onBack = { nav.popBackStack() },
        actions = {
            IconButton(onClick = { nav.navigate(EditSourceRoute(source.id)) }) { Icon(Icons.Outlined.Edit, contentDescription = "Edit source") }
        },
    ) {
        item(key = "summary") {
            SummaryCard {
                Text(source.balanceLabel, style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
                FitText(money(balance, source.currency), MaterialTheme.typography.displaySmall, color = colors.onSummarySurface)
                Text("From the posted ledger", style = MaterialTheme.typography.bodySmall, color = colors.onSummarySurfaceVariant)
                source.creditLimitMinor?.takeIf { source.isLiability }?.let { limit ->
                    val available = limit - balance
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(if (available >= 0) "Available credit" else "Over limit by", style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant)
                            FitText(money(kotlin.math.abs(available), source.currency), MaterialTheme.typography.bodyLarge)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Credit limit", style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant)
                            FitText(money(limit, source.currency), MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                if (pendingCount > 0) {
                    Text(
                        "$pendingCount pending ${if (pendingCount == 1) "entry" else "entries"} (${money(pending, source.currency, SignStyle.ALWAYS)}) not included yet",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSummarySurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        item(key = "actions") {
            val usable = source.isUsable
            ActionChips(
                buildList {
                    if (usable) add(ChipAction("Record transaction", Icons.Outlined.PostAdd) { nav.navigate(RecordTransactionRoute(source.id)) })
                    if (usable && source.isLiability) add(ChipAction("Pay card", Icons.Outlined.CreditCard) { nav.navigate(PayCardRoute(source.id)) })
                    if (usable && !source.isLiability) add(ChipAction("Transfer", Icons.Outlined.SwapHoriz) { nav.navigate(TransferRoute(source.id)) })
                    add(ChipAction("Balance snapshots", Icons.Outlined.History) { nav.navigate(SnapshotsRoute(source.id)) })
                    add(ChipAction("Attachments", Icons.Outlined.AttachFile) { nav.navigate(AttachmentsRoute("SOURCE", source.id)) })
                    add(ChipAction("Edit", Icons.Outlined.Edit) { nav.navigate(EditSourceRoute(source.id)) })
                },
                Modifier.padding(top = 4.dp),
            )
        }
        if (!source.isUsable) {
            item(key = "unusable") {
                InfoBanner(
                    if (source.isArchived) "This source is archived. Its entries stay in reports; restore it to record new activity."
                    else "This source is closed and cannot receive new entries.",
                    icon = Icons.Outlined.Info,
                )
            }
        }
        item(key = "details-h") { SectionHeader("Details") }
        item(key = "details") {
            RowGroup {
                DetailRow("Type", source.type.label)
                source.institution?.let { GroupDivider(); DetailRow("Institution", it) }
                source.maskedNumber?.let { GroupDivider(); DetailRow(if (source.type == PaymentSourceType.CREDIT_CARD) "Card" else "Account", "·· $it") }
                if (source.type == PaymentSourceType.CREDIT_CARD || source.billDay != null) {
                    GroupDivider(); DetailRow("Statement day", source.billDay?.let { "Day $it" } ?: "Not set")
                }
                if (source.type == PaymentSourceType.CREDIT_CARD || source.dueDay != null) {
                    GroupDivider(); DetailRow("Payment due day", source.dueDay?.let { "Day $it" } ?: "Not set")
                }
                GroupDivider(); DetailRow(source.openingLabel(), money(source.openingBalanceMinor, source.currency))
                GroupDivider(); DetailRow("Currency", source.currency)
                GroupDivider(); DetailRow("Status", if (source.isArchived) "${source.status.label} · Archived" else source.status.label)
                source.description?.let { GroupDivider(); DetailRow("Description", it) }
            }
        }
        item(key = "entries-h") {
            SectionHeader("Entries", action = {
                Text("${entries.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            })
        }
        if (entries.isEmpty()) {
            item(key = "entries-empty") {
                EmptyState(Icons.Outlined.PostAdd, "No entries yet", "Purchases, credits, transfers and other transactions on this account appear here.")
            }
        } else {
            item(key = "entries") {
                LongGroup(entries) { item ->
                    EntryRow(engine, item, settings.zone) {
                        val expenseId = item.event.expenseId
                        if (item.event.type == TransactionType.PURCHASE && expenseId != null) nav.navigate(ExpenseDetailsRoute(expenseId))
                        else nav.navigate(TransactionDetailsRoute(item.event.id))
                    }
                }
            }
        }
    }
}

// -------------------------------------------------------------------------------------------------
// 26 · Edit payment source

/** 26 · Edit payment source: the same form, prefilled; the balance is read-only from the posted ledger. */
@Composable
fun EditSourceScreen(nav: NavController, sourceId: String) {
    val engine = rememberEngine()
    if (engine == null) { Loading(); return }
    val source = engine.snapshot.sourceById[sourceId]
    if (source == null) {
        LedgerScaffold(title = "Edit payment source", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.AccountBalanceWallet, "Account not found", "This payment source no longer exists.") }
        }
        return
    }
    EditSourceForm(nav, source, engine.snapshot)
}

@Composable
private fun EditSourceForm(nav: NavController, source: PaymentSource, snapshot: LedgerSnapshot) {
    val submitter = rememberSubmitter()
    var fields by rememberSaveable(source.id) { mutableStateOf(SourceFields.from(source)) }
    var icon by rememberSaveable(source.id, stateSaver = IconChoice.Saver) { mutableStateOf(IconChoice(source.icon)) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    var confirmArchive by rememberSaveable { mutableStateOf(false) }
    val locked = remember(snapshot, source.id) { snapshot.hasHistory(source.id) }
    // Keep the stored values once they are fixed; the writer enforces the same rule.
    val shown = if (locked) fields.copy(currency = source.currency) else fields
    val fixedOpening = if (locked) source.openingBalanceMinor else null
    val errors = if (attempted) shown.errors(fixedOpening) else null
    val typeOptions = if (locked) PaymentSourceType.entries.filter { it.defaultBalanceKind == source.balanceKind } else PaymentSourceType.entries
    val colors = LedgerTheme.colors

    fun save() {
        attempted = true
        val draft = shown.toDraft(source.id, fixedOpening, icon.toDraft()) ?: return
        submitter.run({ ledger.records { saveSource(draft) } }) { nav.popBackStack() }
    }

    FormScaffold(
        title = "Edit payment source",
        onBack = { nav.popBackStack() },
        context = source.displayName,
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                SecondaryButton(
                    if (source.isArchived) "Restore" else "Archive",
                    onClick = { confirmArchive = true },
                    icon = if (source.isArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
                    modifier = Modifier.weight(1f),
                )
                PrimaryButton("Save changes", onClick = ::save, busy = submitter.busy, modifier = Modifier.weight(1f))
            }
        },
    ) {
        SummaryCard {
            Text(source.balanceLabel, style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
            FitText(money(snapshot.balanceOf(source.id), source.currency), MaterialTheme.typography.headlineMedium, color = colors.onSummarySurface)
            Text(
                "From the posted ledger. Record a transaction or adjustment to change it.",
                style = MaterialTheme.typography.bodySmall, color = colors.onSummarySurfaceVariant,
            )
        }
        if (source.isArchived) StatusPill("Archived")
        SourceFormFields(
            fields = shown.let { if (locked) it.copy(opening = MoneyFormatter.toInput(source.openingBalanceMinor, source.currency)) else it },
            onChange = { fields = it },
            icon = { IconField(nav, fields.name.ifBlank { fields.type.label }, icon, { icon = it }, LedgerIcons.source(fields.type)) },
            errors = errors,
            typeOptions = typeOptions,
            moneyLocked = locked,
        )
    }

    if (confirmArchive) {
        val archive = !source.isArchived
        ConfirmDialog(
            title = if (archive) "Archive ${source.name}?" else "Restore ${source.name}?",
            body = if (archive) "It leaves the account list and cannot receive new entries. Its posted entries and balance stay in reports. You can restore it later."
            else "It returns to the account list and can receive new entries again.",
            confirmText = if (archive) "Archive" else "Restore",
            onConfirm = {
                confirmArchive = false
                submitter.run({ ledger.records { setSourceArchived(source.id, archive) } }) { nav.popBackStack() }
            },
            onDismiss = { confirmArchive = false },
        )
    }
}
