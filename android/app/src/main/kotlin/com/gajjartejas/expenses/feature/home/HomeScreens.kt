package com.gajjartejas.expenses.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.components.AddButton
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.ErrorBanner
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.BackButton
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.ScreenHeader
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.theme.Dimens
import com.gajjartejas.expenses.feature.common.ActivityRowItem
import com.gajjartejas.expenses.feature.common.NetSpendingCard
import com.gajjartejas.expenses.feature.common.RangeFields
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberRange
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberSettings
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.navigation.AddExpenseGraph
import com.gajjartejas.expenses.navigation.DateRangeRoute
import com.gajjartejas.expenses.navigation.ExpenseDetailsRoute
import com.gajjartejas.expenses.navigation.ExpensesRoute
import com.gajjartejas.expenses.navigation.PendingConversionsRoute
import com.gajjartejas.expenses.navigation.SearchRoute
import com.gajjartejas.expenses.navigation.TransactionDetailsRoute
import com.gajjartejas.expenses.reporting.ActivityRow
import com.gajjartejas.expenses.reporting.QuickFilter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

fun NavController.openActivity(row: ActivityRow) {
    if (row.event.type == TransactionType.PURCHASE && row.expenseId != null) navigate(ExpenseDetailsRoute(row.expenseId))
    else navigate(TransactionDetailsRoute(row.event.id))
}

private const val RECENT = 8

/** 01 · My Expenses: net spending and recent activity for an inclusive From/To range. */
@Composable
fun HomeScreen(nav: NavController) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val range = rememberRange()
    val filter by container.reporting.filter.collectAsStateWithLifecycle()
    val settings = rememberSettings()
    if (engine == null) { Loading(); return }
    val (total, activity) = rememberReport(engine.sizeOf(range), engine, range, filter) {
        engine.total(range, filter) to engine.eventsIn(range, filter).take(RECENT).map(engine::row)
    } ?: run { Loading(); return }

    LedgerScaffold(
        title = "My Expenses",
        context = "${LedgerDates.range(range)} · posted, in ${settings.reportingCurrency}",
        actions = { IconButton(onClick = { nav.navigate(SearchRoute) }) { Icon(Icons.Outlined.Search, contentDescription = "Search expenses") } },
        floatingActionButton = {
            AddButton("Add expense", onClick = { nav.navigate(AddExpenseGraph()) })
        },
    ) {
        item(key = "range") { RangeFields(range, onOpen = { nav.navigate(DateRangeRoute) }) }
        item(key = "total") {
            NetSpendingCard(total, onIncomplete = { nav.navigate(PendingConversionsRoute) })
        }
        item(key = "chips") {
            ChoiceChips(
                options = QuickFilter.entries,
                selected = setOf(filter.quick),
                label = { it.label },
                onToggle = { q -> container.reporting.updateFilter { it.copy(quick = q) } },
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (filter.advancedCount > 0) {
            item(key = "filters") {
                TextButton(onClick = { container.reporting.updateFilter { it.clearedAdvanced() } }) {
                    Icon(Icons.Outlined.Close, contentDescription = null)
                    Text("  Clear ${filter.advancedCount} filter${if (filter.advancedCount > 1) "s" else ""}")
                }
            }
        }
        item(key = "recent") {
            SectionHeader("Recent activity", action = { TextButton(onClick = { nav.navigate(ExpensesRoute) }) { Text("See all") } })
        }
        if (activity.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Icons.Outlined.ReceiptLong,
                    "Nothing posted in this range",
                    "Add an expense, or choose other dates to see earlier activity.",
                )
            }
        } else {
            item(key = "rows") {
                RowGroup {
                    activity.forEachIndexed { i, row ->
                        if (i > 0) GroupDivider()
                        ActivityRowItem(row, onClick = { nav.openActivity(row) }, showDate = true)
                    }
                }
            }
        }
    }
}

/** 02 · Date range: pick From and To; a single day is valid. Applying updates the dashboard and filters together. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateRangeScreen(nav: NavController) {
    val container = LocalAppContainer.current
    val range = rememberRange()
    val submitter = rememberSubmitter()
    fun millis(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    fun date(m: Long) = Instant.ofEpochMilli(m).atZone(ZoneOffset.UTC).toLocalDate()
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = millis(range.from),
        initialSelectedEndDateMillis = millis(range.to),
        initialDisplayMode = DisplayMode.Picker,
    )
    val from = state.selectedStartDateMillis?.let(::date)
    // A single tapped day is a valid one-day range.
    val to = state.selectedEndDateMillis?.let(::date) ?: from
    val validated = DateRange.validated(from, to)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Date range") },
                navigationIcon = { BackButton({ nav.popBackStack() }, Icons.Outlined.Close, "Close") },
                actions = {
                    TextButton(onClick = {
                        val now = LedgerDates.localDate(container.clock.now(), container.settings.settings.value.zone)
                        val month = DateRange.monthOf(now)
                        state.setSelection(millis(month.from), millis(month.to))
                    }) { Text("This month") }
                },
            )
        },
        bottomBar = {
            BottomActionBar {
                SecondaryButton("Cancel", onClick = { nav.popBackStack() }, modifier = Modifier.weight(1f))
                PrimaryButton(
                    "Apply dates",
                    enabled = validated.isSuccess,
                    onClick = {
                        container.reporting.setRange(validated.getOrThrow())
                        nav.popBackStack()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        },
        snackbarHost = { SnackbarHost(submitter.snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxWidth()) {
            Column(Modifier.padding(horizontal = Dimens.sideInset)) {
                ScreenHeader("Choose dates", "Both dates are included. Activity and totals use the reporting time zone.")
                RangeSummary(from, to)
                validated.exceptionOrNull()?.let { ErrorBanner(it.message ?: "Choose dates", Modifier.padding(top = 8.dp)) }
            }
            DateRangePicker(
                state = state,
                modifier = Modifier.weight(1f),
                title = null,
                headline = null,
                showModeToggle = true,
            )
        }
    }
}

@Composable
private fun RangeSummary(from: LocalDate?, to: LocalDate?) {
    androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(Dimens.fieldGap)) {
        Column(Modifier.weight(1f)) {
            Text("From", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(from?.let(LedgerDates::day) ?: "Choose", style = MaterialTheme.typography.titleMedium)
        }
        Column(Modifier.weight(1f)) {
            Text("To", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(to?.let(LedgerDates::day) ?: "Choose", style = MaterialTheme.typography.titleMedium)
        }
    }
    androidx.compose.foundation.layout.Spacer(Modifier.height(4.dp))
}
