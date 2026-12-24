package com.example.expenses.feature.insights.budgets

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.example.expenses.core.model.Budget
import com.example.expenses.core.model.BudgetPeriod
import com.example.expenses.core.model.CategoryType
import com.example.expenses.core.money.MoneyFormatter
import com.example.expenses.core.money.MoneyParser
import com.example.expenses.core.money.ParseResult
import com.example.expenses.core.money.SignStyle
import com.example.expenses.core.time.LedgerDates
import com.example.expenses.core.ui.LedgerIcons
import com.example.expenses.core.ui.components.AmountField
import com.example.expenses.core.ui.components.AmountTone
import com.example.expenses.core.ui.components.BottomActionBar
import com.example.expenses.core.ui.components.ConfirmDialog
import com.example.expenses.core.ui.components.DateField
import com.example.expenses.core.ui.components.DetailRow
import com.example.expenses.core.ui.components.EmptyState
import com.example.expenses.core.ui.components.FormScaffold
import com.example.expenses.core.ui.components.GroupDivider
import com.example.expenses.core.ui.components.IconBadge
import com.example.expenses.core.ui.components.InfoBanner
import com.example.expenses.core.ui.components.LedgerCard
import com.example.expenses.core.ui.components.LedgerRow
import com.example.expenses.core.ui.components.LedgerScaffold
import com.example.expenses.core.ui.components.LedgerTextField
import com.example.expenses.core.ui.components.Loading
import com.example.expenses.core.ui.components.Option
import com.example.expenses.core.ui.components.PairedFields
import com.example.expenses.core.ui.components.PickerField
import com.example.expenses.core.ui.components.PrimaryButton
import com.example.expenses.core.ui.components.RowGroup
import com.example.expenses.core.ui.components.SecondaryButton
import com.example.expenses.core.ui.components.SectionHeader
import com.example.expenses.core.ui.components.StatusPill
import com.example.expenses.core.ui.components.SummaryCard
import com.example.expenses.core.ui.components.UsageBar
import com.example.expenses.core.ui.components.currencyOptions
import com.example.expenses.core.ui.theme.LedgerTheme
import com.example.expenses.data.LedgerSnapshot
import com.example.expenses.feature.common.budgetReferenceDate
import com.example.expenses.feature.common.rememberEngine
import com.example.expenses.feature.common.rememberSettings
import com.example.expenses.feature.common.rememberStableId
import com.example.expenses.feature.common.rememberSubmitter
import com.example.expenses.feature.common.today
import com.example.expenses.feature.home.openActivity
import com.example.expenses.feature.insights.percentOf
import com.example.expenses.feature.insights.plural
import com.example.expenses.feature.insights.zoneOptions
import com.example.expenses.ledger.BudgetDraft
import com.example.expenses.navigation.BudgetDetailsRoute
import com.example.expenses.navigation.EditBudgetRoute
import com.example.expenses.navigation.PendingConversionsRoute
import com.example.expenses.navigation.SaveEquivalentRoute
import com.example.expenses.reporting.BudgetStatus
import com.example.expenses.core.model.TransactionType
import java.time.LocalDate
import java.time.ZoneId

private fun categoryLabel(snapshot: LedgerSnapshot, budget: Budget) =
    budget.categoryId?.let { snapshot.categoryPath(it) } ?: "All spending"

private fun periodText(status: BudgetStatus) = "${LedgerDates.day(status.period.from)} – ${LedgerDates.day(status.period.to)}"

private fun remainingText(status: BudgetStatus): String {
    val currency = status.budget.currency
    return if (status.isOver) "${MoneyFormatter.format(-status.remainingMinor, currency)} over"
    else "${MoneyFormatter.format(status.remainingMinor, currency)} available"
}

// -------------------------------------------------------------------------------------------------
// 40 · Budgets

/** 40 · Budgets: each active budget's current period, net spending against its limit and the amount left. */
@Composable
fun BudgetsScreen(nav: NavController) {
    val engine = rememberEngine()
    val asOf = budgetReferenceDate()
    var showArchived by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val active = remember(engine, asOf) {
        snapshot.budgets.filter { !it.isArchived }
            .sortedWith(compareByDescending<Budget> { it.isActive }.thenBy { it.name.lowercase() })
            .map { engine.budgetStatus(it, asOf) }
    }
    val archived = remember(snapshot) { snapshot.budgets.filter { it.isArchived }.sortedBy { it.name.lowercase() } }

    LedgerScaffold(
        title = "Budgets",
        context = "Net spending by posting date, in the period that includes ${LedgerDates.day(asOf)}",
        onBack = { nav.popBackStack() },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { nav.navigate(EditBudgetRoute()) },
                icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                text = { Text("Add budget") },
            )
        },
    ) {
        if (active.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Icons.Outlined.Savings, "No budgets yet",
                    "Set a limit for a week, month, quarter or year. Purchases add to it; cashback and refunds reduce it.",
                )
            }
        }
        active.forEach { status ->
            item(key = status.budget.id) {
                BudgetCard(status, snapshot, onClick = { nav.navigate(BudgetDetailsRoute(status.budget.id)) })
            }
        }
        if (archived.isNotEmpty()) {
            item(key = "archived-h") {
                SectionHeader("Archived (${archived.size})", action = {
                    IconButton(onClick = { showArchived = !showArchived }) {
                        Icon(
                            if (showArchived) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = if (showArchived) "Hide archived budgets" else "Show archived budgets",
                        )
                    }
                })
            }
            if (showArchived) {
                item(key = "archived") {
                    RowGroup {
                        archived.forEachIndexed { i, budget ->
                            if (i > 0) GroupDivider()
                            LedgerRow(
                                title = budget.name,
                                subtitle = "${categoryLabel(snapshot, budget)} · ${budget.period.label}",
                                icon = budget.categoryId?.let { snapshot.categoryById[it] }?.let { LedgerIcons.category(it.icon) } ?: Icons.Outlined.Savings,
                                amount = MoneyFormatter.format(budget.amountMinor, budget.currency),
                                amountLabel = "Archived",
                                amountTone = AmountTone.MUTED,
                                onClick = { nav.navigate(BudgetDetailsRoute(budget.id)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BudgetCard(status: BudgetStatus, snapshot: LedgerSnapshot, onClick: () -> Unit) {
    val budget = status.budget
    val currency = budget.currency
    val percent = percentOf(status.spentMinor.coerceAtLeast(0), budget.amountMinor)
    val category = budget.categoryId?.let { snapshot.categoryById[it] }
    val description = buildString {
        append(budget.name).append(" budget, ").append(categoryLabel(snapshot, budget)).append(". ")
        append(MoneyFormatter.format(status.spentMinor, currency)).append(" net spent of ").append(MoneyFormatter.format(budget.amountMinor, currency)).append(". ")
        append(remainingText(status)).append(".")
        if (status.isIncomplete) append(" Incomplete.")
        if (!budget.isActive) append(" Inactive.")
    }
    LedgerCard {
        Column(
            Modifier.fillMaxWidth().clickable(onClick = onClick).semantics(mergeDescendants = true) { contentDescription = description }.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                IconBadge(category?.let { LedgerIcons.category(it.icon) } ?: Icons.Outlined.Savings)
                Column(Modifier.weight(1f)) {
                    Text(budget.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${categoryLabel(snapshot, budget)} · ${budget.period.label}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!budget.isActive) StatusPill("Inactive")
            }
            Text(periodText(status), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    "${MoneyFormatter.format(status.spentMinor, currency)} spent",
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                )
                Text("of ${MoneyFormatter.format(budget.amountMinor, currency)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            UsageBar(status.fraction, status.isOver)
            Row {
                Text(
                    remainingText(status),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (status.isOver) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (percent != null) Text("$percent% used", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (status.isIncomplete) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "Incomplete: ${plural(status.incompleteCount, "posting")} ${if (status.incompleteCount == 1) "needs" else "need"} a value in $currency",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// -------------------------------------------------------------------------------------------------
// 41 · Budget details

/** 41 · Budget details: limit, usage, the postings that make up net spending, and the settings used to group them. */
@Composable
fun BudgetDetailsScreen(nav: NavController, budgetId: String) {
    val engine = rememberEngine()
    val asOf = budgetReferenceDate()
    val submitter = rememberSubmitter()
    var confirmArchive by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val budget = snapshot.budgets.firstOrNull { it.id == budgetId }
    if (budget == null) {
        LedgerScaffold(title = "Budget", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.Savings, "Budget not found", "It may have been removed.") }
        }
        return
    }
    val status = remember(engine, budget, asOf) { engine.budgetStatus(budget, asOf) }
    val currency = budget.currency
    val colors = LedgerTheme.colors
    val zone = runCatching { ZoneId.of(budget.timeZone) }.getOrDefault(engine.context.zone)

    LedgerScaffold(
        title = budget.name,
        context = "${categoryLabel(snapshot, budget)} · ${budget.period.label.lowercase()} budget",
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        actions = {
            IconButton(onClick = { nav.navigate(EditBudgetRoute(budget.id)) }) { Icon(Icons.Outlined.Edit, contentDescription = "Edit budget") }
        },
        bottomBar = {
            BottomActionBar {
                if (budget.isArchived) {
                    SecondaryButton("Restore", onClick = {
                        submitter.run({ ledger.records { setBudgetArchived(budget.id, false) } }) { submitter.message("Budget restored") }
                    }, modifier = Modifier.weight(1f))
                } else {
                    SecondaryButton("Archive", onClick = { confirmArchive = true }, modifier = Modifier.weight(1f))
                }
                PrimaryButton("Edit budget", onClick = { nav.navigate(EditBudgetRoute(budget.id)) }, modifier = Modifier.weight(1f))
            }
        },
    ) {
        item(key = "summary") {
            SummaryCard {
                Text("Net spent", style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
                Text(MoneyFormatter.format(status.spentMinor, currency), style = MaterialTheme.typography.displaySmall)
                Text("of ${MoneyFormatter.format(budget.amountMinor, currency)} limit · ${periodText(status)}", style = MaterialTheme.typography.bodyMedium, color = colors.onSummarySurfaceVariant)
                UsageBar(status.fraction, status.isOver)
                Row {
                    Column(Modifier.weight(1f)) {
                        Text(if (status.isOver) "Over limit" else "Remaining", style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant)
                        Text(
                            MoneyFormatter.format(if (status.isOver) -status.remainingMinor else status.remainingMinor, currency),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (status.isOver) MaterialTheme.colorScheme.error else colors.onSummarySurface,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Used", style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant)
                        Text(percentOf(status.spentMinor.coerceAtLeast(0), budget.amountMinor)?.let { "$it%" } ?: "—", style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (status.isIncomplete) {
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.Info, contentDescription = null, tint = colors.onSummarySurfaceVariant)
                        Text(
                            "Incomplete: ${plural(status.incompleteCount, "posting")} ${if (status.incompleteCount == 1) "needs" else "need"} a value in $currency. Net spent is the known subtotal.",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSummarySurfaceVariant, modifier = Modifier.weight(1f),
                        )
                    }
                    TextButton(onClick = { nav.navigate(PendingConversionsRoute) }) { Text("Add missing values") }
                }
            }
        }
        if (budget.isArchived) {
            item(key = "archived") { InfoBanner("Archived. It no longer appears with active budgets; restoring it brings it back unchanged.", icon = Icons.Outlined.Info) }
        }
        item(key = "settings-h") { SectionHeader("Settings") }
        item(key = "settings") {
            RowGroup {
                DetailRow("Limit", MoneyFormatter.format(budget.amountMinor, currency))
                GroupDivider()
                DetailRow("Period", budget.period.label)
                GroupDivider()
                DetailRow("Period shown", periodText(status))
                GroupDivider()
                DetailRow("Starts", LedgerDates.day(budget.startDate))
                GroupDivider()
                DetailRow("Ends", budget.endDate?.let(LedgerDates::day) ?: "No end date")
                GroupDivider()
                DetailRow("Category", categoryLabel(snapshot, budget))
                GroupDivider()
                DetailRow("Currency", currency)
                GroupDivider()
                DetailRow("Reporting time zone", budget.timeZone)
                GroupDivider()
                DetailRow("Status", when {
                    budget.isArchived -> "Archived"
                    budget.isActive -> "Active"
                    else -> "Inactive"
                })
            }
        }
        item(key = "zone-note") {
            Text(
                "Postings count in the period that contains their posting date in ${budget.timeZone}.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item(key = "lines-h") { SectionHeader("Postings this period") }
        if (status.lines.isEmpty()) {
            item(key = "lines-empty") {
                Text("Nothing posted in this period yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            item(key = "lines") {
                RowGroup {
                    status.lines.forEachIndexed { i, (impact, share) ->
                        if (i > 0) GroupDivider()
                        val row = engine.row(impact.event)
                        val credit = (share ?: 0) < 0
                        val date = LedgerDates.localDate(impact.event.effectiveInstant, zone)
                        val kind = when (impact.event.type) {
                            TransactionType.PURCHASE -> "Purchase"
                            TransactionType.CASHBACK -> "Cashback"
                            TransactionType.REFUND -> "Refund"
                            TransactionType.REVERSAL -> "Taken back"
                            else -> impact.event.type.label
                        }
                        LedgerRow(
                            title = row.title,
                            subtitle = listOf(LedgerDates.day(date), row.subtitle).filter { it.isNotBlank() }.joinToString(" · "),
                            icon = LedgerIcons.transaction(impact.event.type),
                            iconContainer = if (credit) colors.creditContainer else null,
                            iconTint = if (credit) colors.credit else null,
                            amount = share?.let { MoneyFormatter.format(it, currency, SignStyle.ALWAYS) } ?: MoneyFormatter.format(impact.event.money),
                            amountTone = when {
                                share == null -> AmountTone.MUTED
                                credit -> AmountTone.CREDIT
                                else -> AmountTone.NEUTRAL
                            },
                            amountLabel = if (share == null) "Needs $currency value" else kind,
                            onClick = { if (share == null) nav.navigate(SaveEquivalentRoute(impact.event.id, status.budget.currency)) else nav.openActivity(row) },
                        )
                    }
                    GroupDivider()
                    LedgerRow(
                        title = "Net spent",
                        subtitle = if (status.isIncomplete) "Known subtotal" else "+ adds to spending · − reduces it",
                        amount = MoneyFormatter.format(status.spentMinor, currency),
                        amountLabel = "Total",
                    )
                }
            }
        }
    }

    if (confirmArchive) {
        ConfirmDialog(
            title = "Archive ${budget.name}?",
            body = "It stops appearing with active budgets. Posted spending, other budgets and history are unchanged. You can restore it later.",
            confirmText = "Archive",
            onConfirm = {
                confirmArchive = false
                submitter.run({ ledger.records { setBudgetArchived(budget.id, true) } }) { nav.popBackStack() }
            },
            onDismiss = { confirmArchive = false },
        )
    }
}

// -------------------------------------------------------------------------------------------------
// 42 · Edit budget

/** 42 · Edit budget: name, limit, currency, category, period, dates and the time zone used to group postings. */
@Composable
fun EditBudgetScreen(nav: NavController, budgetId: String?) {
    val engine = rememberEngine()
    val settings = rememberSettings()
    val today = today()
    val submitter = rememberSubmitter()
    val newId = rememberStableId()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val existing = budgetId?.let { id -> snapshot.budgets.firstOrNull { it.id == id } }
    if (budgetId != null && existing == null) {
        LedgerScaffold(title = "Edit budget", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.Savings, "Budget not found", "It may have been removed.") }
        }
        return
    }

    var name by rememberSaveable { mutableStateOf(existing?.name ?: "") }
    var currency by rememberSaveable { mutableStateOf(existing?.currency ?: settings.reportingCurrency) }
    var amountText by rememberSaveable { mutableStateOf(existing?.let { MoneyFormatter.toInput(it.amountMinor, it.currency) } ?: "") }
    var categoryId by rememberSaveable { mutableStateOf(existing?.categoryId) }
    var period by rememberSaveable { mutableStateOf(existing?.period ?: BudgetPeriod.MONTHLY) }
    var startDate by rememberSaveable { mutableStateOf(existing?.startDate ?: today.withDayOfMonth(1)) }
    var endDate by rememberSaveable { mutableStateOf<LocalDate?>(existing?.endDate) }
    var timeZone by rememberSaveable { mutableStateOf(existing?.timeZone ?: settings.reportingZone) }
    var isActive by rememberSaveable { mutableStateOf(existing?.isActive ?: true) }
    var attempted by rememberSaveable { mutableStateOf(false) }

    val categoryOptions = remember(snapshot) {
        listOf(Option<String?>(null, "All spending")) + snapshot.categories
            .filter { !it.isArchived && it.type == CategoryType.EXPENSE || it.id == existing?.categoryId }
            .map { Option<String?>(it.id, snapshot.categoryPath(it.id)) }
            .sortedBy { it.label.lowercase() }
    }
    val parsed = MoneyParser.parse(amountText, currency, allowZero = true)
    val nameError = if (name.isBlank()) "Enter a name" else null
    val amountError = (parsed as? ParseResult.Error)?.message
    val endError = when {
        period == BudgetPeriod.CUSTOM && endDate == null -> "A custom period needs an end date"
        endDate != null && endDate!!.isBefore(startDate) -> "Must be on or after the start date"
        else -> null
    }
    val valid = nameError == null && amountError == null && endError == null

    fun save() {
        attempted = true
        val minor = (parsed as? ParseResult.Ok)?.minor ?: return
        if (!valid) return
        val draft = BudgetDraft(
            id = existing?.id ?: newId, name = name.trim(), amountMinor = minor, currency = currency, categoryId = categoryId,
            timeZone = timeZone, period = period, startDate = startDate, endDate = endDate, isActive = isActive,
        )
        submitter.run({ ledger.records { saveBudget(draft) } }) { nav.popBackStack() }
    }

    FormScaffold(
        title = if (existing == null) "Add budget" else "Edit budget",
        onBack = { nav.popBackStack() },
        context = "Purchases and charges add to a budget; linked cashback and refunds reduce it.",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    if (existing == null) "Save budget" else "Save changes",
                    onClick = ::save, busy = submitter.busy, modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        LedgerTextField(name, { name = it }, "Budget name", error = if (attempted) nameError else null)
        PairedFields {
            AmountField(
                amountText, { amountText = it }, currency, "Limit", modifier = Modifier.weight(1f),
                error = if (attempted) amountError else null,
            )
            PickerField("Currency", currencyOptions(currency), currency, { currency = it }, modifier = Modifier.weight(1f))
        }
        PickerField(
            "Category", categoryOptions, categoryId, { categoryId = it },
            supporting = if (categoryId == null) "Counts every eligible posting once" else "Counts only the shares allocated to this category and its subcategories",
        )
        PickerField("Period", BudgetPeriod.entries.map { Option(it, it.label) }, period, { period = it })
        PairedFields {
            DateField("Start date", startDate, { startDate = it }, modifier = Modifier.weight(1f))
            DateField(
                "End date", endDate, { endDate = it }, modifier = Modifier.weight(1f),
                error = if (attempted || endDate != null) endError else null,
                supporting = if (period == BudgetPeriod.CUSTOM) "Required" else "Optional",
            )
        }
        if (endDate != null && period != BudgetPeriod.CUSTOM) {
            TextButton(onClick = { endDate = null }) { Text("Remove end date") }
        }
        PickerField(
            "Time zone", zoneOptions(timeZone), timeZone, { timeZone = it },
            supporting = "Postings are grouped into periods by their posting date in this zone",
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Active", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Inactive budgets keep their settings but are shown as paused",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = isActive, onCheckedChange = { isActive = it })
        }
        if (currency != settings.reportingCurrency) {
            InfoBanner(
                "Postings in other currencies need a value in $currency before they count. Until then this budget is marked incomplete.",
                icon = Icons.Outlined.Info,
            )
        }
    }
}
