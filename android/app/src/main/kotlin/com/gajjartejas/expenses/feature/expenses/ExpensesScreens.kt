package com.gajjartejas.expenses.feature.expenses

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.ManageSearch
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.Category
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.SignStyle
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.components.BackButton
import com.gajjartejas.expenses.core.ui.components.AddButton
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.FitText
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.LongGroup
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.ScrollingChips
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.SummaryCard
import com.gajjartejas.expenses.core.ui.theme.Dimens
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.feature.common.ActivityRowItem
import com.gajjartejas.expenses.feature.common.RangeFields
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberRange
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.toggle
import com.gajjartejas.expenses.feature.home.openActivity
import com.gajjartejas.expenses.navigation.AddExpenseGraph
import com.gajjartejas.expenses.navigation.DateRangeRoute
import com.gajjartejas.expenses.navigation.FilterRoute
import com.gajjartejas.expenses.navigation.SearchRoute
import com.gajjartejas.expenses.reporting.ActivityFilter
import com.gajjartejas.expenses.reporting.QuickFilter
import com.gajjartejas.expenses.reporting.SpendingEngine
import com.gajjartejas.expenses.reporting.SpendingTotal
import java.time.LocalDate

private class Day(val date: LocalDate, val events: List<LedgerEvent>, val net: String)

private class PeriodReport(val total: SpendingTotal, val categories: List<Category>, val count: Int, val days: List<Day>)

private fun periodReport(engine: SpendingEngine, range: DateRange, filter: ActivityFilter): PeriodReport {
    val total = engine.total(range, filter)
    val events = engine.eventsIn(range, filter)
    // From the allocations, so a category whose only posting still lacks a conversion is offered too.
    val used = engine.impactsIn(range).flatMapTo(HashSet()) { impact -> impact.event.allocations.map { it.categoryId } }
    val days = events.groupBy { LedgerDates.localDate(it.effectiveInstant, engine.context.zone) }.map { (date, dayEvents) ->
        val impacts = dayEvents.mapNotNull { engine.impact(it) }
        val known = impacts.mapNotNull { it.signedMinor }
        val missing = impacts.any { it.isIncomplete }
        Day(date, dayEvents, when {
            missing && known.isEmpty() -> "Not converted"
            missing -> "${MoneyFormatter.format(known.sum(), total.currency)} · incomplete"
            else -> MoneyFormatter.format(known.sum(), total.currency)
        })
    }
    return PeriodReport(total, used.map(engine::topLevel).distinct().mapNotNull { engine.snapshot.categoryById[it] }.sortedBy { it.name }, events.size, days)
}

/** 03 · Expenses: purchases and credits grouped by posting date. 06 is its empty state. */
@Composable
fun ExpensesScreen(nav: NavController) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val range = rememberRange()
    val filter by container.reporting.filter.collectAsStateWithLifecycle()
    if (engine == null) { Loading(); return }
    val report = rememberReport(engine.sizeOf(range), engine, range, filter) { periodReport(engine, range, filter) } ?: run { Loading(); return }
    val total = report.total

    LedgerScaffold(
        title = "Expenses",
        context = "${LedgerDates.range(range)} · ${report.count} ${if (report.count == 1) "entry" else "entries"}",
        actions = {
            IconButton(onClick = { nav.navigate(SearchRoute) }) { Icon(Icons.Outlined.Search, contentDescription = "Search") }
            IconButton(onClick = { nav.navigate(FilterRoute) }) {
                BadgedBox(badge = { if (filter.advancedCount > 0) Badge { Text(filter.advancedCount.toString()) } }) {
                    Icon(Icons.Outlined.FilterList, contentDescription = "Filter expenses")
                }
            }
        },
        floatingActionButton = {
            AddButton("Add expense", onClick = { nav.navigate(AddExpenseGraph()) })
        },
    ) {
        item(key = "range") { RangeFields(range, onOpen = { nav.navigate(DateRangeRoute) }) }
        item(key = "chips") {
            val selected = filter.categoryIds
            ScrollingChips(
                options = listOf<String?>(null) + report.categories.map { it.id },
                selected = if (selected.isEmpty()) setOf(null) else selected.map { it as String? }.toSet(),
                label = { id -> id?.let { engine.snapshot.categoryName(it) } ?: "All categories" },
                onToggle = { id ->
                    container.reporting.updateFilter { f ->
                        if (id == null) f.copy(categoryIds = emptySet()) else f.copy(categoryIds = if (id in f.categoryIds) emptySet() else setOf(id))
                    }
                },
            )
        }
        item(key = "total") {
            SummaryCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Net spending", style = MaterialTheme.typography.labelLarge, color = LedgerTheme.colors.onSummarySurfaceVariant)
                        FitText(MoneyFormatter.format(total.netMinor, total.currency), MaterialTheme.typography.headlineSmall)
                    }
                    if (total.isIncomplete) Text("Incomplete", style = MaterialTheme.typography.labelMedium, color = LedgerTheme.colors.onSummarySurfaceVariant)
                }
            }
        }
        if (report.count == 0) {
            item(key = "empty") { NoMatchingActivity(range, filter, onAdjust = { nav.navigate(DateRangeRoute) }, onClear = { container.reporting.setFilter(ActivityFilter()) }) }
        }
        report.days.forEach { day ->
            item(key = "d-${day.date}") {
                SectionHeader(LedgerDates.dayWithWeekday(day.date), action = {
                    Text(day.net, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                })
            }
            item(key = "g-${day.date}") {
                LongGroup(day.events) { event ->
                    val row = remember(engine, event) { engine.row(event) }
                    ActivityRowItem(row, onClick = { nav.openActivity(row) })
                }
            }
        }
    }
}

/** 06 · No matching activity: explains why the list is empty and offers a way back. */
@Composable
fun NoMatchingActivity(range: DateRange, filter: ActivityFilter, onAdjust: () -> Unit, onClear: () -> Unit) {
    val reasons = buildList {
        add(
            if (range.from == range.to) "No posted or pending activity on ${LedgerDates.day(range.from)}"
            else "No posted or pending activity between ${LedgerDates.day(range.from)} and ${LedgerDates.day(range.to)}",
        )
        if (filter.quick != QuickFilter.ALL) add("only ${filter.quick.label.lowercase()} are shown")
        if (filter.categoryIds.isNotEmpty()) add("a category filter is on")
        if (filter.accountIds.isNotEmpty()) add("an account filter is on")
        if (filter.methodIds.isNotEmpty()) add("a Paid via filter is on")
    }
    EmptyState(Icons.Outlined.SearchOff, "No matching activity", reasons.joinToString("; ") + ".") {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryButton("Adjust dates", onClick = onAdjust)
            if (!filter.isDefault) PrimaryButton("Clear filters", onClick = onClear)
        }
    }
}

/** 04 · Search expenses: finds a purchase and its related activity by text, across all dates. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(nav: NavController) {
    val engine = rememberEngine()
    var query by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // The words searched for stay with what they found, since a large ledger answers a moment after the typing.
    val (searched, results) = rememberReport(engine?.snapshot?.events?.size ?: 0, engine, query) { query to engine?.search(query).orEmpty() } ?: ("" to emptyList())
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it },
                        placeholder = { Text("Merchant, item or note") },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Outlined.Search, null) },
                        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear search") } },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {}),
                        shape = MaterialTheme.shapes.extraLarge,
                        modifier = Modifier.fillMaxWidth().padding(end = 12.dp).focusRequester(focus),
                    )
                },
                navigationIcon = { BackButton({ nav.popBackStack() }) },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = Dimens.sideInset, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                query.isBlank() -> item {
                    EmptyState(Icons.Outlined.ManageSearch, "Search expenses", "Type a merchant, item, account or note. Results include rewards and refunds linked to a purchase.")
                }
                searched.isBlank() -> item { Loading() }
                results.isEmpty() -> item { EmptyState(Icons.Outlined.SearchOff, "No results for “$searched”", "Check the spelling or try fewer words.") }
                else -> {
                    item {
                        Text(
                            "${results.size} result${if (results.size == 1) "" else "s"}",
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    item {
                        LongGroup(results) { event ->
                            val row = remember(engine, event) { engine!!.row(event) }
                            ActivityRowItem(row, onClick = { nav.openActivity(row) }, showDate = true)
                        }
                    }
                }
            }
        }
    }
}

/** 05 · Filter expenses: date, category, account and payment method. Account and method match on the same entry. */
@Composable
fun FilterScreen(nav: NavController) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val range = rememberRange()
    val active by container.reporting.filter.collectAsStateWithLifecycle()
    var draft by remember { mutableStateOf(active) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val parents = remember(snapshot) { snapshot.categories.filter { it.parentId == null && !it.isArchived } }
    val sources = remember(snapshot) { snapshot.sources.filter { !it.isArchived } }
    val methods = remember(snapshot) { snapshot.methods.filter { !it.isArchived && it.type != PaymentMethodType.UNKNOWN } + snapshot.methods.filter { it.type == PaymentMethodType.UNKNOWN } }
    val (matches, total) = rememberReport(engine.sizeOf(range), engine, range, draft) { engine.eventsIn(range, draft).size to engine.total(range, draft) }
        ?: run { Loading(); return }

    LedgerScaffold(
        title = "Filter expenses",
        context = "Choices in a group match any; groups must all match.",
        onBack = { nav.popBackStack() },
        bottomBar = {
            BottomActionBar {
                SecondaryButton("Clear", onClick = { draft = ActivityFilter(quick = draft.quick) }, modifier = Modifier.weight(1f))
                PrimaryButton("Apply filters", onClick = { container.reporting.setFilter(draft); nav.popBackStack() }, modifier = Modifier.weight(1f))
            }
        },
    ) {
        item { SectionHeader("Dates") }
        item { RangeFields(range, onOpen = { nav.navigate(DateRangeRoute) }) }
        item { SectionHeader("Show") }
        item {
            ChoiceChips(QuickFilter.entries, setOf(draft.quick), { it.label }, { draft = draft.copy(quick = it) })
        }
        item { SectionHeader("Category") }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ChoiceChips(parents.map { it.id }, draft.categoryIds, { snapshot.categoryName(it) }, { draft = draft.copy(categoryIds = draft.categoryIds.toggle(it)) })
                val children = parents.filter { it.id in draft.categoryIds }.flatMap { p -> snapshot.childrenByCategory[p.id].orEmpty() }
                if (children.isNotEmpty()) {
                    Text("Includes subcategories. Narrow to:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ChoiceChips(children.map { it.id }, draft.categoryIds, { snapshot.categoryName(it) }, { draft = draft.copy(categoryIds = draft.categoryIds.toggle(it)) })
                }
            }
        }
        item { SectionHeader("Account") }
        item {
            if (sources.isEmpty()) Text("No accounts yet", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChoiceChips(sources.map { it.id }, draft.accountIds, { snapshot.sourceById[it]!!.name }, { draft = draft.copy(accountIds = draft.accountIds.toggle(it)) })
        }
        item { SectionHeader("Paid via") }
        item {
            ChoiceChips(methods.map { it.id }, draft.methodIds, { snapshot.methodById[it]!!.name }, { draft = draft.copy(methodIds = draft.methodIds.toggle(it)) })
        }
        item {
            InfoBanner(
                "$matches matching ${if (matches == 1) "event" else "events"} · net ${MoneyFormatter.format(total.netMinor, total.currency, SignStyle.NEGATIVE_ONLY)}",
                Modifier.padding(top = 12.dp),
            )
        }
    }
}
