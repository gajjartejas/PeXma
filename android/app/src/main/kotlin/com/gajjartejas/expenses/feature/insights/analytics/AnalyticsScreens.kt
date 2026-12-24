package com.gajjartejas.expenses.feature.insights.analytics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.RecurringExpenseStatus
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.SignStyle
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.LedgerIcons
import com.gajjartejas.expenses.core.ui.components.AmountTone
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.LongGroup
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.feature.common.NetSpendingCard
import com.gajjartejas.expenses.feature.common.RangeFields
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberRange
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberSettings
import com.gajjartejas.expenses.feature.home.openActivity
import com.gajjartejas.expenses.feature.insights.ChartBar
import com.gajjartejas.expenses.feature.insights.ComparisonLine
import com.gajjartejas.expenses.feature.insights.ShareRow
import com.gajjartejas.expenses.feature.insights.SignedBarChart
import com.gajjartejas.expenses.feature.insights.compactMoney
import com.gajjartejas.expenses.feature.insights.percentOf
import com.gajjartejas.expenses.feature.insights.plural
import com.gajjartejas.expenses.feature.insights.weekLabel
import com.gajjartejas.expenses.navigation.BudgetsRoute
import com.gajjartejas.expenses.navigation.CategoryAnalyticsRoute
import com.gajjartejas.expenses.navigation.DateRangeRoute
import com.gajjartejas.expenses.navigation.MethodAnalyticsRoute
import com.gajjartejas.expenses.navigation.PendingConversionsRoute
import com.gajjartejas.expenses.navigation.RecurringRoute
import com.gajjartejas.expenses.navigation.SaveEquivalentRoute
import com.gajjartejas.expenses.reporting.ActivityFilter
import com.gajjartejas.expenses.reporting.ActivityRow
import com.gajjartejas.expenses.reporting.CategoryLine
import com.gajjartejas.expenses.reporting.MethodLine
import com.gajjartejas.expenses.reporting.QuickFilter
import com.gajjartejas.expenses.reporting.SpendingEngine
import com.gajjartejas.expenses.reporting.SpendingImpact
import com.gajjartejas.expenses.reporting.SpendingTotal
import kotlin.math.abs

// -------------------------------------------------------------------------------------------------
// 07 · Analytics overview

/** 07 · Analytics: net spending by week and by category for the shared range and filters. */
@Composable
fun AnalyticsScreen(nav: NavController) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val range = rememberRange()
    val filter by container.reporting.filter.collectAsStateWithLifecycle()
    val settings = rememberSettings()
    if (engine == null) { Loading(); return }
    // Same calculation as the Home and Expenses headers.
    val (total, weeks, categories) = rememberReport(engine.sizeOf(range), engine, range, filter) {
        Triple(engine.total(range, filter), engine.byWeek(range, filter), engine.byCategory(range, filter))
    } ?: run { Loading(); return }
    val currency = total.currency

    LedgerScaffold(
        title = "Analytics",
        context = "${LedgerDates.range(range)} · posted, in ${settings.reportingCurrency}",
    ) {
        item(key = "range") { RangeFields(range, onOpen = { nav.navigate(DateRangeRoute) }) }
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
            item(key = "advanced") {
                TextButton(onClick = { container.reporting.updateFilter { it.clearedAdvanced() } }) {
                    Icon(Icons.Outlined.Close, contentDescription = null)
                    Text("  Clear ${plural(filter.advancedCount, "filter")}")
                }
            }
        }
        item(key = "total") { NetSpendingCard(total, onIncomplete = { nav.navigate(PendingConversionsRoute) }) }

        item(key = "gross") { GrossVersusNet(total) }

        item(key = "weeks-h") { SectionHeader("By week") }
        item(key = "weeks") {
            val bars = weeks.map { w ->
                ChartBar(
                    label = weekLabel(w.range),
                    value = w.total.netMinor,
                    valueText = compactMoney(w.total.netMinor, currency) + if (w.total.isIncomplete) "*" else "",
                )
            }
            val description = "Net spending by week. " + weeks.joinToString("; ") { w ->
                "${weekLabel(w.range)}: ${MoneyFormatter.format(w.total.netMinor, currency)}" + if (w.total.isIncomplete) ", incomplete" else ""
            }
            RowGroup {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SignedBarChart(bars, description)
                    if (weeks.any { it.total.isIncomplete }) {
                        Text(
                            "* Incomplete: a posting that week has no value in $currency yet.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (weeks.any { it.total.netMinor < 0 }) {
                        Text(
                            "Bars below the line are weeks where cashback and refunds exceeded charges.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item(key = "cat-h") {
            SectionHeader("By category", action = {
                TextButton(onClick = { nav.navigate(MethodAnalyticsRoute) }) { Text("By payment method") }
            })
        }
        if (categories.isEmpty()) {
            item(key = "cat-empty") {
                EmptyState(
                    Icons.Outlined.Insights, "No spending in this range",
                    if (total.isIncomplete) "Postings without a value in ${total.currency} are not shown until one is saved."
                    else "Choose other dates or clear the quick filter to see a breakdown.",
                )
            }
        } else {
            item(key = "cat") { CategoryBreakdown(categories, total, engine, onOpen = { nav.navigate(CategoryAnalyticsRoute(it)) }) }
        }

        item(key = "more-h") { SectionHeader("Plan and review") }
        item(key = "more") {
            val budgets = engine.snapshot.budgets.count { !it.isArchived }
            val schedules = engine.snapshot.recurring.count { it.status == RecurringExpenseStatus.ACTIVE }
            RowGroup {
                LedgerRow(
                    title = "Budgets", subtitle = if (budgets == 0) "Set a limit for a period" else plural(budgets, "budget"),
                    icon = Icons.Outlined.Savings, onClick = { nav.navigate(BudgetsRoute) },
                    trailing = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null) },
                )
                GroupDivider()
                LedgerRow(
                    title = "Recurring expenses", subtitle = if (schedules == 0) "Track expected payments" else plural(schedules, "active schedule"),
                    icon = Icons.Outlined.EventRepeat, onClick = { nav.navigate(RecurringRoute) },
                    trailing = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null) },
                )
            }
        }
    }
}

/** Gross purchases against net spending after cashback and refunds, e.g. ₹1,398 → ₹1,393. */
@Composable
private fun GrossVersusNet(total: SpendingTotal) {
    val currency = total.currency
    val otherCharges = (total.chargesMinor - total.purchasesMinor).coerceAtLeast(0)
    val scale = maxOf(total.purchasesMinor, total.chargesMinor, abs(total.netMinor), total.creditsMinor, 1L).toFloat()
    RowGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "${MoneyFormatter.format(total.purchasesMinor, currency)} in gross purchases, " +
                    "${MoneyFormatter.format(total.netMinor, currency)} after cashback and refunds" +
                    if (total.isIncomplete) " (known subtotal)." else ".",
                style = MaterialTheme.typography.bodyMedium,
            )
            ComparisonLine("Gross purchases", MoneyFormatter.format(total.purchasesMinor, currency), total.purchasesMinor / scale, negative = false)
            if (otherCharges > 0) {
                ComparisonLine("Fees, taxes and other charges", MoneyFormatter.format(otherCharges, currency, SignStyle.ALWAYS), otherCharges / scale, negative = false)
            }
            ComparisonLine(
                "Cashback and refunds",
                MoneyFormatter.format(-total.creditsMinor, currency, SignStyle.ALWAYS),
                total.creditsMinor / scale, negative = total.creditsMinor > 0,
            )
            ComparisonLine("Net after credits", MoneyFormatter.format(total.netMinor, currency), abs(total.netMinor) / scale, negative = total.netMinor < 0)
        }
    }
}

/** A signed category list: shares that reduce spending (cashback, refunds) show “−” in the credit color. */
@Composable
private fun CategoryBreakdown(lines: List<CategoryLine>, total: SpendingTotal, engine: SpendingEngine, onOpen: (String?) -> Unit) {
    val currency = total.currency
    val signed = lines.any { it.netMinor < 0 } || total.netMinor == 0L
    val sign = if (signed) SignStyle.ALWAYS else SignStyle.NEGATIVE_ONLY
    val maxAbs = lines.maxOf { abs(it.netMinor) }.coerceAtLeast(1L).toFloat()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (signed) {
            Text(
                "+ adds to spending · − reduces it (cashback and refunds)",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RowGroup {
            lines.forEachIndexed { i, line ->
                if (i > 0) GroupDivider()
                val category = line.categoryId?.let { engine.snapshot.categoryById[it] }
                val amount = MoneyFormatter.format(line.netMinor, currency, sign)
                val share = if (line.netMinor >= 0) percentOf(line.netMinor, total.netMinor) else null
                val detail = buildList {
                    add(plural(line.eventCount, "posting"))
                    if (line.creditsMinor > 0) add("${MoneyFormatter.format(-line.creditsMinor, currency)} credits")
                    if (share != null) add("$share% of net")
                }.joinToString(" · ")
                ShareRow(
                    title = line.name,
                    subtitle = detail,
                    icon = category?.let { LedgerIcons.category(it.icon) } ?: Icons.Outlined.Category,
                    amount = amount,
                    amountLabel = if (line.netMinor < 0) "Net credit" else "Net",
                    fraction = abs(line.netMinor) / maxAbs,
                    negative = line.netMinor < 0,
                    onClick = { onOpen(line.categoryId) },
                    accessibilityLabel = "${line.name}, net ${if (line.netMinor < 0) "credit" else "spending"} ${MoneyFormatter.format(line.netMinor, currency)}, $detail",
                )
            }
        }
        if (total.isIncomplete) {
            Text(
                "${plural(total.incompleteCount, "posting")} without a value in $currency ${if (total.incompleteCount == 1) "is" else "are"} not in this breakdown yet.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// -------------------------------------------------------------------------------------------------
// 08 · Category analytics

private data class CategoryEvent(val impact: SpendingImpact, val shareMinor: Long?)

private data class CategoryReport(val total: SpendingTotal, val events: List<CategoryEvent>, val subcategories: List<CategoryLine>)

private fun categoryReport(engine: SpendingEngine, range: com.gajjartejas.expenses.core.time.DateRange, shared: ActivityFilter, categoryId: String?): CategoryReport {
    val currency = engine.context.currency
    if (categoryId == null) {
        // Uncategorized money: shares with no category.
        val filter = shared.copy(categoryIds = emptySet())
        var net = 0L; var charges = 0L; var credits = 0L; var purchases = 0L; var incomplete = 0
        val events = engine.impactsIn(range, filter).mapNotNull { impact ->
            if (impact.isIncomplete) {
                if (impact.event.allocations.isNotEmpty()) return@mapNotNull null
                incomplete++
                return@mapNotNull CategoryEvent(impact, null)
            }
            val shares = engine.shares(impact).filter { it.first == null }
            if (shares.isEmpty()) return@mapNotNull null
            val share = shares.sumOf { it.second }
            net += share
            if (share >= 0) charges += share else credits += -share
            if (impact.event.type == TransactionType.PURCHASE && share > 0) purchases += share
            CategoryEvent(impact, share)
        }
        val total = SpendingTotal(currency, net, charges, credits, purchases, incomplete, events.size)
        return CategoryReport(total, events, emptyList())
    }
    val filter = shared.copy(categoryIds = setOf(categoryId))
    val wanted = engine.snapshot.withDescendants(categoryId)
    val total = engine.total(range, filter)
    val events = engine.impactsIn(range, filter).mapNotNull { impact ->
        if (impact.isIncomplete) return@mapNotNull CategoryEvent(impact, null)
        val shares = engine.shares(impact).filter { it.first in wanted }
        if (shares.isEmpty()) return@mapNotNull null
        CategoryEvent(impact, shares.sumOf { it.second })
    }
    val subcategories = engine.byCategory(range, filter, parentsOnly = false).filter { it.categoryId in wanted }
    return CategoryReport(total, events, subcategories)
}

/** 08 · Category analytics: the category's net for the range, its subcategories and each signed share, so the total reconciles. */
@Composable
fun CategoryAnalyticsScreen(nav: NavController, categoryId: String?) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val range = rememberRange()
    val filter by container.reporting.filter.collectAsStateWithLifecycle()
    val settings = rememberSettings()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val category = categoryId?.let { snapshot.categoryById[it] }
    val title = if (categoryId == null) "Uncategorized" else snapshot.categoryPath(categoryId)
    val report = rememberReport(engine.sizeOf(range), engine, range, filter, categoryId) { categoryReport(engine, range, filter, categoryId) } ?: run { Loading(); return }
    val currency = report.total.currency
    val hasChildren = categoryId != null && snapshot.childrenByCategory[categoryId].orEmpty().isNotEmpty()

    LedgerScaffold(
        title = title,
        longTitle = title.length > 18,
        context = "${LedgerDates.range(range)} · posted, in ${settings.reportingCurrency}",
        onBack = { nav.popBackStack() },
    ) {
        if (categoryId != null && category == null) {
            item(key = "missing") { EmptyState(Icons.Outlined.Category, "Category not found", "It may have been removed. Go back to Analytics to choose another.") }
            return@LedgerScaffold
        }
        item(key = "range") { RangeFields(range, onOpen = { nav.navigate(DateRangeRoute) }) }
        item(key = "total") {
            NetSpendingCard(
                report.total,
                label = "Net spending in ${category?.name ?: "Uncategorized"}",
                onIncomplete = { nav.navigate(PendingConversionsRoute) },
            )
        }
        if (hasChildren) {
            item(key = "sub-h") { SectionHeader("Subcategories") }
            if (report.subcategories.isEmpty()) {
                item(key = "sub-empty") {
                    Text("No subcategory spending in this range.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                item(key = "sub") {
                    val maxAbs = report.subcategories.maxOf { abs(it.netMinor) }.coerceAtLeast(1L).toFloat()
                    RowGroup {
                        report.subcategories.forEachIndexed { i, line ->
                            if (i > 0) GroupDivider()
                            val isSelf = line.categoryId == categoryId
                            val sub = line.categoryId?.let { snapshot.categoryById[it] }
                            val name = if (isSelf) "${line.name} (no subcategory)" else line.name
                            ShareRow(
                                title = name,
                                subtitle = plural(line.eventCount, "posting"),
                                icon = sub?.let { LedgerIcons.category(it.icon) },
                                amount = MoneyFormatter.format(line.netMinor, currency, SignStyle.ALWAYS),
                                amountLabel = if (line.netMinor < 0) "Net credit" else "Net",
                                fraction = abs(line.netMinor) / maxAbs,
                                negative = line.netMinor < 0,
                                onClick = if (isSelf || line.categoryId == null) null else ({ nav.navigate(CategoryAnalyticsRoute(line.categoryId)) }),
                            )
                        }
                    }
                }
            }
        }
        item(key = "ev-h") { SectionHeader("Postings in this category") }
        if (report.events.isEmpty()) {
            item(key = "ev-empty") {
                EmptyState(Icons.Outlined.Insights, "Nothing posted here", "No posted spending in ${category?.name ?: "Uncategorized"} for these dates and filters.")
            }
        } else {
            item(key = "ev-note") {
                Text(
                    "Each line is this category’s share: + adds to spending, − reduces it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item(key = "ev") {
                LongGroup(
                    report.events,
                    footer = {
                        LedgerRow(
                            title = "Net in ${category?.name ?: "Uncategorized"}",
                            subtitle = if (report.total.isIncomplete) "Known subtotal" else plural(report.events.size, "posting"),
                            amount = MoneyFormatter.format(report.total.netMinor, currency),
                            amountLabel = "Total",
                        )
                    },
                ) { ev ->
                        val row = remember(engine, ev) { engine.row(ev.impact.event) }
                        val credit = (ev.shareMinor ?: 0) < 0
                        val colors = LedgerTheme.colors
                        val kind = when (ev.impact.event.type) {
                            TransactionType.PURCHASE -> "Purchase"
                            TransactionType.CASHBACK -> "Cashback"
                            TransactionType.REFUND -> "Refund"
                            TransactionType.REVERSAL -> "Taken back"
                            else -> ev.impact.event.type.label
                        }
                        LedgerRow(
                            title = row.title,
                            subtitle = listOf(LedgerDates.day(row.date), row.subtitle).filter { it.isNotBlank() }.joinToString(" · "),
                            icon = LedgerIcons.transaction(ev.impact.event.type),
                            iconContainer = if (credit) colors.creditContainer else null,
                            iconTint = if (credit) colors.credit else null,
                            amount = ev.shareMinor?.let { MoneyFormatter.format(it, currency, SignStyle.ALWAYS) } ?: MoneyFormatter.format(ev.impact.event.money),
                            amountTone = when {
                                ev.shareMinor == null -> AmountTone.MUTED
                                credit -> AmountTone.CREDIT
                                else -> AmountTone.NEUTRAL
                            },
                            amountLabel = if (ev.shareMinor == null) "Needs $currency value" else kind,
                            onClick = {
                                if (ev.shareMinor == null) nav.navigate(SaveEquivalentRoute(ev.impact.event.id)) else nav.openActivity(row)
                            },
                        )
                }
            }
        }
    }
}

// -------------------------------------------------------------------------------------------------
// 09 · Payment method analytics

/** 09 · Payment method analytics: spending grouped by the balance-owning account, then by how it was paid. */
@Composable
fun MethodAnalyticsScreen(nav: NavController) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val range = rememberRange()
    val filter by container.reporting.filter.collectAsStateWithLifecycle()
    val settings = rememberSettings()
    if (engine == null) { Loading(); return }
    val (total, lines) = rememberReport(engine.sizeOf(range), engine, range, filter) { engine.total(range, filter) to engine.byMethod(range, filter) }
        ?: run { Loading(); return }
    val groups = remember(lines) {
        lines.groupBy { it.sourceId }.entries
            .map { (sourceId, methods) -> Triple(sourceId, methods, methods.sumOf { it.netMinor }) }
            .sortedByDescending { it.third }
    }
    val currency = total.currency
    val maxAbs = lines.maxOfOrNull { abs(it.netMinor) }?.coerceAtLeast(1L)?.toFloat() ?: 1f

    LedgerScaffold(
        title = "By payment method",
        context = "${LedgerDates.range(range)} · posted, in ${settings.reportingCurrency}",
        onBack = { nav.popBackStack() },
    ) {
        item(key = "range") { RangeFields(range, onOpen = { nav.navigate(DateRangeRoute) }) }
        item(key = "total") { NetSpendingCard(total, onIncomplete = { nav.navigate(PendingConversionsRoute) }) }
        item(key = "explain") {
            InfoBanner(
                "Payment methods have no balance. The account owns the balance: a debit card and a UPI app linked to " +
                    "the same bank account both draw on that account.",
                icon = Icons.Outlined.Info,
            )
        }
        if (groups.isEmpty()) {
            item(key = "empty") {
                EmptyState(Icons.Outlined.CreditCard, "No spending in this range", "Choose other dates to compare accounts and payment methods.")
            }
        }
        groups.forEach { (sourceId, methods, accountNet) ->
            val source = engine.snapshot.sourceById[sourceId]
            item(key = "h-$sourceId") {
                SectionHeader(source?.displayName ?: methods.first().sourceName, action = {
                    Text(MoneyFormatter.format(accountNet, currency), style = MaterialTheme.typography.titleSmall)
                })
            }
            item(key = "g-$sourceId") {
                RowGroup {
                    methods.forEachIndexed { i, line ->
                        if (i > 0) GroupDivider()
                        val label = methodLabel(engine, line, source?.type)
                        val share = if (line.netMinor >= 0) percentOf(line.netMinor, accountNet) else null
                        val subtitle = listOfNotNull(plural(line.eventCount, "posting"), share?.let { "$it% of this account" }).joinToString(" · ")
                        ShareRow(
                            title = label,
                            subtitle = subtitle,
                            icon = methodIcon(engine, line, source?.type),
                            amount = MoneyFormatter.format(line.netMinor, currency, if (line.netMinor < 0) SignStyle.ALWAYS else SignStyle.NEGATIVE_ONLY),
                            amountLabel = if (line.netMinor < 0) "Net credit" else "Paid via",
                            fraction = abs(line.netMinor) / maxAbs,
                            negative = line.netMinor < 0,
                            accessibilityLabel = "$label from ${source?.name ?: line.sourceName}, ${MoneyFormatter.format(line.netMinor, currency)}, $subtitle",
                        )
                    }
                }
            }
            if (methods.size > 1) {
                item(key = "n-$sourceId") {
                    Text(
                        "${methods.joinToString(" and ") { methodLabel(engine, it, source?.type) }} ${if (methods.size == 2) "both" else "all"} draw on ${source?.name ?: "this account"}, which holds the balance.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (total.isIncomplete) {
            item(key = "incomplete") {
                TextButton(onClick = { nav.navigate(PendingConversionsRoute) }) {
                    Text("${plural(total.incompleteCount, "posting")} missing a value in $currency · Review")
                }
            }
        }
    }
}

private fun methodLabel(engine: SpendingEngine, line: MethodLine, sourceType: PaymentSourceType?): String {
    val method = line.methodId?.let { engine.snapshot.methodById[it] }
    return when {
        method == null -> when (sourceType) {
            PaymentSourceType.CREDIT_CARD -> "Charged to the card"
            PaymentSourceType.CASH -> "Cash"
            PaymentSourceType.DIGITAL_WALLET -> "Wallet balance"
            else -> "No method recorded"
        }
        method.type == PaymentMethodType.UNKNOWN -> "Method not known"
        else -> method.name
    }
}

private fun methodIcon(engine: SpendingEngine, line: MethodLine, sourceType: PaymentSourceType?) =
    line.methodId?.let { engine.snapshot.methodById[it] }?.let {
        when (it.type) {
            PaymentMethodType.DEBIT_CARD -> Icons.Outlined.CreditCard
            PaymentMethodType.BANK_TRANSFER, PaymentMethodType.DIRECT_DEBIT -> Icons.Outlined.AccountBalance
            PaymentMethodType.UPI -> Icons.Outlined.QrCode2
            else -> Icons.Outlined.Payments
        }
    } ?: sourceType?.let(LedgerIcons::source) ?: Icons.Outlined.AccountBalance
