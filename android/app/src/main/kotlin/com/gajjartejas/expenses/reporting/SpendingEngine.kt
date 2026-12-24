package com.gajjartejas.expenses.reporting

import com.gajjartejas.expenses.core.model.Budget
import com.gajjartejas.expenses.core.model.BudgetPeriod
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.Expense
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.Link
import com.gajjartejas.expenses.core.model.RecurringExpense
import com.gajjartejas.expenses.core.model.RelationshipType
import com.gajjartejas.expenses.core.model.TransactionStatus
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.model.ValuationStatus
import com.gajjartejas.expenses.core.money.Allocation
import com.gajjartejas.expenses.core.money.Money
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.data.LedgerSnapshot
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** The reporting currency and time zone used to assign postings to periods. */
data class ReportContext(val currency: String, val zone: ZoneId)

enum class QuickFilter(val label: String) { ALL("All"), NEEDS("Needs"), WANTS("Wants"), SUBSCRIPTIONS("Subscriptions") }

/** Choices within a group combine with OR; groups combine with AND. Account and method must match on the same entry. */
data class ActivityFilter(
    val quick: QuickFilter = QuickFilter.ALL,
    val categoryIds: Set<String> = emptySet(),
    val accountIds: Set<String> = emptySet(),
    val methodIds: Set<String> = emptySet(),
) {
    val advancedCount: Int get() = listOf(categoryIds, accountIds, methodIds).count { it.isNotEmpty() }
    val isDefault: Boolean get() = quick == QuickFilter.ALL && advancedCount == 0

    fun clearedAdvanced() = copy(categoryIds = emptySet(), accountIds = emptySet(), methodIds = emptySet())
}

/** One posted event's effect on spending, in the reporting currency. */
data class SpendingImpact(
    val event: LedgerEvent,
    /** +1 increases spending (purchases, charges, clawbacks); −1 reduces it (cashback, refunds). */
    val sign: Int,
    /** Magnitude in the reporting currency; null while a conversion is missing. */
    val amountMinor: Long?,
) {
    val signedMinor: Long? get() = amountMinor?.let { it * sign }
    val isIncomplete: Boolean get() = amountMinor == null
}

data class SpendingTotal(
    val currency: String,
    /** Known net spending. When [incompleteCount] > 0 this is a subtotal. */
    val netMinor: Long = 0,
    val chargesMinor: Long = 0,
    val creditsMinor: Long = 0,
    val purchasesMinor: Long = 0,
    val incompleteCount: Int = 0,
    val eventCount: Int = 0,
) {
    val isIncomplete get() = incompleteCount > 0
    val net get() = Money(netMinor, currency)
}

data class CategoryLine(val categoryId: String?, val name: String, val netMinor: Long, val chargesMinor: Long, val creditsMinor: Long, val eventCount: Int)

data class MethodLine(val sourceId: String, val methodId: String?, val sourceName: String, val methodName: String, val netMinor: Long, val eventCount: Int)

data class PeriodLine(val range: DateRange, val total: SpendingTotal)

enum class Movement { OUT, IN, BETWEEN }

/** A row in Activity: an account movement with its spending effect, if any. */
data class ActivityRow(
    val event: LedgerEvent,
    val title: String,
    val subtitle: String,
    val date: LocalDate,
    val movement: Movement,
    val amount: Money,
    val impact: SpendingImpact?,
    val expenseId: String?,
    val kindLabel: String,
) {
    val isPending get() = event.status == TransactionStatus.PENDING
    val hasNoSpendingImpact get() = impact == null
}

data class LinkedEvent(val event: LedgerEvent, val link: Link, val label: String, val signedEffectMinor: Long?)

data class ExpenseSummary(
    val expense: Expense,
    val purchases: List<LedgerEvent>,
    val currency: String,
    val paidMinor: Long,
    val pendingPaidMinor: Long,
    val correctionsMinor: Long,
    val chargesMinor: Long,
    val cashbackMinor: Long,
    val pendingCashbackMinor: Long,
    val takenBackMinor: Long,
    val refundsMinor: Long,
    val linked: List<LinkedEvent>,
    val incomplete: Boolean,
) {
    val netCostMinor get() = paidMinor + correctionsMinor + chargesMinor - cashbackMinor + takenBackMinor - refundsMinor
    val currentPaidMinor get() = paidMinor + correctionsMinor
}

data class BudgetStatus(
    val budget: Budget,
    val period: DateRange,
    val spentMinor: Long,
    val incompleteCount: Int,
    val lines: List<Pair<SpendingImpact, Long?>>,
) {
    val remainingMinor get() = budget.amountMinor - spentMinor
    val fraction: Float get() = if (budget.amountMinor <= 0) 0f else (spentMinor.toFloat() / budget.amountMinor).coerceAtLeast(0f)
    val isOver get() = spentMinor > budget.amountMinor
    val isIncomplete get() = incompleteCount > 0
}

class SpendingEngine(val snapshot: LedgerSnapshot, val context: ReportContext) {

    // ---------------------------------------------------------------------------------------------
    // Rules

    /** Applies the spending rules to one event. Returns null for events that never affect spending. */
    fun impact(event: LedgerEvent, currency: String = context.currency): SpendingImpact? {
        if (event.status != TransactionStatus.POSTED) return null
        val sign = spendingSign(event) ?: return null
        return SpendingImpact(event, sign, reportingAmount(event, currency))
    }

    private fun spendingSign(event: LedgerEvent): Int? {
        val direction = event.direction ?: return null
        val debitIsSpend = if (direction == EntryDirection.DEBIT) 1 else -1
        return when (event.type) {
            TransactionType.PURCHASE, TransactionType.TAX, TransactionType.BANK_FEE, TransactionType.FOREX_FEE -> debitIsSpend
            // Interest charged is a cost; interest earned is income and outside spending.
            TransactionType.INTEREST -> if (direction == EntryDirection.DEBIT) 1 else null
            TransactionType.CASHBACK, TransactionType.REFUND -> debitIsSpend
            TransactionType.REVERSAL -> debitIsSpend
            TransactionType.ADJUSTMENT -> {
                val target = snapshot.linksFrom[event.id].orEmpty().firstOrNull { it.type == RelationshipType.ADJUSTMENT_OF }
                    ?.let { snapshot.eventById[it.targetId] }
                if (target != null && target.type != TransactionType.ADJUSTMENT && spendingSign(target) != null) debitIsSpend else null
            }
            else -> null
        }
    }

    /** The event amount in [currency]: the original amount, the billed entry amount, or a saved equivalent. */
    fun reportingAmount(event: LedgerEvent, currency: String = context.currency): Long? {
        if (event.currency == currency) return event.amountMinor
        val billed = event.entries.filter { it.currency == currency }
        if (billed.isNotEmpty()) return billed.sumOf { it.amountMinor }
        return snapshot.valuationsByEvent[event.id].orEmpty()
            .firstOrNull { it.currency == currency && it.status == ValuationStatus.SAVED }?.equivalentMinor
    }

    /**
     * Signed category shares of an impact, summing to its signed amount. Uses allocations in the reporting currency,
     * or scales the event-currency allocations to the reporting amount. Unallocated money is under a null category.
     */
    fun shares(impact: SpendingImpact): List<Pair<String?, Long>> {
        val amount = impact.amountMinor ?: return emptyList()
        val event = impact.event
        val inReporting = event.allocations.filter { it.currency == context.currency }
        val base = inReporting.ifEmpty { event.allocations.filter { it.currency == event.currency } }
        if (base.isEmpty()) return listOf(null to amount * impact.sign)
        val baseSum = base.sumOf { it.amountMinor }
        val scaled = if (baseSum == amount) base.map { it.categoryId to it.amountMinor }
        else Allocation.largestRemainder(amount, base.map { it.categoryId to it.amountMinor })
        return scaled.map { (category, share) -> category as String? to share * impact.sign }
    }

    // ---------------------------------------------------------------------------------------------
    // Filtering

    fun matches(event: LedgerEvent, filter: ActivityFilter): Boolean {
        val expense = snapshot.effectiveExpense(event)
        val quickOk = when (filter.quick) {
            QuickFilter.ALL -> true
            QuickFilter.NEEDS -> expense?.classification?.necessity?.isNeed == true
            QuickFilter.WANTS -> expense?.classification?.necessity?.let { !it.isNeed } == true
            QuickFilter.SUBSCRIPTIONS -> expense?.isSubscription == true
        }
        if (!quickOk) return false
        if (filter.accountIds.isNotEmpty() || filter.methodIds.isNotEmpty()) {
            val entryOk = event.entries.any { entry ->
                (filter.accountIds.isEmpty() || entry.sourceId in filter.accountIds) &&
                    (filter.methodIds.isEmpty() || entry.methodId in filter.methodIds)
            }
            if (!entryOk) return false
        }
        if (filter.categoryIds.isNotEmpty()) {
            val wanted = expandCategories(filter.categoryIds)
            if (eventCategories(event).none { it in wanted }) return false
        }
        return true
    }

    fun expandCategories(ids: Set<String>): Set<String> = ids.flatMap { snapshot.withDescendants(it) }.toSet()

    private fun eventCategories(event: LedgerEvent): Set<String> = buildSet {
        event.allocations.forEach { add(it.categoryId) }
        addAll(event.categoryLabels)
        snapshot.effectiveExpense(event)?.categoryIds?.let(::addAll)
        snapshot.relatedPurchase(event.id)?.takeIf { it.id != event.id }?.let { p ->
            p.allocations.forEach { add(it.categoryId) }
            addAll(p.categoryLabels)
        }
    }

    /** Hidden from ordinary browsing: archived events and events of archived expenses. Totals still include them. */
    fun isHidden(event: LedgerEvent): Boolean = event.isArchived || snapshot.effectiveExpense(event)?.isArchived == true

    // ---------------------------------------------------------------------------------------------
    // Totals

    fun impactsIn(range: DateRange, filter: ActivityFilter = ActivityFilter(), currency: String = context.currency, zone: ZoneId = context.zone): List<SpendingImpact> {
        val start = range.startInstant(zone)
        val end = range.endExclusiveInstant(zone)
        return snapshot.events.asSequence()
            .filter { it.status == TransactionStatus.POSTED && it.postedDate != null }
            .filter { !it.postedDate!!.isBefore(start) && it.postedDate.isBefore(end) }
            .mapNotNull { impact(it, currency) }
            .filter { matches(it.event, filter) }
            .toList()
    }

    /** Net spending for a range. Each eligible event counts once; with a category filter only matching shares count. */
    fun total(range: DateRange, filter: ActivityFilter = ActivityFilter()): SpendingTotal {
        val impacts = impactsIn(range, filter)
        val wanted = filter.categoryIds.takeIf { it.isNotEmpty() }?.let(::expandCategories)
        var net = 0L
        var charges = 0L
        var credits = 0L
        var purchases = 0L
        var incomplete = 0
        impacts.forEach { impact ->
            if (impact.isIncomplete) { incomplete++; return@forEach }
            val signed = if (wanted == null) impact.signedMinor!! else shares(impact).filter { it.first in wanted }.sumOf { it.second }
            net += signed
            if (signed >= 0) charges += signed else credits += -signed
            if (impact.event.type == TransactionType.PURCHASE && signed > 0) purchases += signed
        }
        return SpendingTotal(context.currency, net, charges, credits, purchases, incomplete, impacts.size)
    }

    fun byCategory(range: DateRange, filter: ActivityFilter = ActivityFilter(), parentsOnly: Boolean = true): List<CategoryLine> {
        val wanted = filter.categoryIds.takeIf { it.isNotEmpty() }?.let(::expandCategories)
        data class Acc(var net: Long = 0, var charges: Long = 0, var credits: Long = 0, var count: Int = 0)
        val acc = linkedMapOf<String?, Acc>()
        impactsIn(range, filter).forEach { impact ->
            shares(impact).forEach { (category, signed) ->
                if (wanted != null && category !in wanted) return@forEach
                val key = if (parentsOnly) category?.let(::topLevel) else category
                val a = acc.getOrPut(key) { Acc() }
                a.net += signed
                if (signed >= 0) a.charges += signed else a.credits += -signed
                a.count++
            }
        }
        return acc.map { (id, a) -> CategoryLine(id, snapshot.categoryName(id), a.net, a.charges, a.credits, a.count) }
            .sortedByDescending { it.netMinor }
    }

    fun topLevel(categoryId: String): String = snapshot.ancestors(categoryId).lastOrNull()?.id ?: categoryId

    fun byWeek(range: DateRange, filter: ActivityFilter = ActivityFilter()): List<PeriodLine> =
        LedgerDates.weeks(range).map { PeriodLine(it, total(it, filter)) }

    /** Spending by the account and payment method on the same entry. */
    fun byMethod(range: DateRange, filter: ActivityFilter = ActivityFilter()): List<MethodLine> {
        val acc = linkedMapOf<Pair<String, String?>, Pair<Long, Int>>()
        impactsIn(range, filter).forEach { impact ->
            val signed = impact.signedMinor ?: return@forEach
            val entry = impact.event.entries.firstOrNull() ?: return@forEach
            val key = entry.sourceId to entry.methodId
            val (sum, count) = acc[key] ?: (0L to 0)
            acc[key] = (sum + signed) to (count + 1)
        }
        return acc.map { (key, value) ->
            MethodLine(
                sourceId = key.first, methodId = key.second,
                sourceName = snapshot.sourceById[key.first]?.name ?: "Account",
                methodName = key.second?.let { snapshot.methodById[it]?.name } ?: "No method",
                netMinor = value.first, eventCount = value.second,
            )
        }.sortedByDescending { it.netMinor }
    }

    // ---------------------------------------------------------------------------------------------
    // Activity and search

    fun activity(range: DateRange, filter: ActivityFilter = ActivityFilter(), includeHidden: Boolean = false): List<ActivityRow> {
        val start = range.startInstant(context.zone)
        val end = range.endExclusiveInstant(context.zone)
        return snapshot.events.asSequence()
            .filter { it.status == TransactionStatus.POSTED || it.status == TransactionStatus.PENDING }
            .filter { !it.effectiveInstant.isBefore(start) && it.effectiveInstant.isBefore(end) }
            .filter { includeHidden || !isHidden(it) }
            .filter { matches(it, filter) }
            .map(::row)
            .sortedWith(compareByDescending<ActivityRow> { it.event.effectiveInstant }.thenBy { it.event.id })
            .toList()
    }

    /** Text search across purchases and their related activity, all dates. Every word must match. */
    fun search(query: String, includeHidden: Boolean = false): List<ActivityRow> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return snapshot.events.asSequence()
            .filter { it.status != TransactionStatus.CANCELLED && it.status != TransactionStatus.FAILED }
            .filter { includeHidden || !isHidden(it) }
            .filter { event -> val text = searchText(event); words.all { it in text } }
            .map(::row)
            .sortedWith(compareByDescending<ActivityRow> { it.event.effectiveInstant }.thenBy { it.event.id })
            .toList()
    }

    private fun searchText(event: LedgerEvent): String = buildString {
        fun add(s: String?) { if (!s.isNullOrBlank()) append(s.lowercase()).append(' ') }
        add(event.description); add(event.notes); add(event.externalId); add(event.type.label)
        val expense = snapshot.effectiveExpense(event)
        add(expense?.title); add(expense?.description)
        expense?.platformId?.let { add(snapshot.platformById[it]?.name) }
        expense?.lines?.forEach { add(snapshot.itemById[it.itemId]?.name); add(snapshot.itemById[it.itemId]?.company) }
        event.entries.forEach { e -> add(snapshot.sourceById[e.sourceId]?.name); e.methodId?.let { add(snapshot.methodById[it]?.name) } }
    }

    fun row(event: LedgerEvent): ActivityRow {
        val expense = snapshot.effectiveExpense(event)
        val purchase = snapshot.relatedPurchase(event.id)?.takeIf { it.id != event.id }
        val purchaseTitle = purchase?.let { snapshot.effectiveExpense(it)?.title ?: it.description }
        val merchant = expense?.platformId?.let { snapshot.platformById[it]?.name }
        val title = when (event.type) {
            TransactionType.PURCHASE -> expense?.title ?: event.description ?: "Purchase"
            TransactionType.CASHBACK -> "Cashback"
            TransactionType.REVERSAL -> if (purchase != null) "Cashback taken back" else event.description ?: "Reversal"
            TransactionType.REFUND -> "Refund"
            TransactionType.ADJUSTMENT -> "Payment correction"
            else -> event.description ?: event.type.label
        }
        val accountText = event.entries.joinToString(" → ") { e ->
            val source = snapshot.sourceById[e.sourceId]?.name ?: "Account"
            val method = e.methodId?.let { snapshot.methodById[it] }?.takeIf { it.type != com.gajjartejas.expenses.core.model.PaymentMethodType.UNKNOWN }?.name
            if (method != null && event.entries.size == 1) "$source · $method" else source
        }
        val context = when (event.type) {
            TransactionType.CASHBACK, TransactionType.REVERSAL, TransactionType.REFUND, TransactionType.ADJUSTMENT ->
                purchaseTitle?.let { "for $it" }
            TransactionType.PURCHASE -> merchant
            else -> null
        }
        val subtitle = listOfNotNull(context, accountText.ifEmpty { null }).joinToString(" · ")
        val movement = when (event.direction) {
            EntryDirection.DEBIT -> Movement.OUT
            EntryDirection.CREDIT -> Movement.IN
            null -> Movement.BETWEEN
        }
        val kindLabel = when {
            event.status == TransactionStatus.PENDING -> "Pending"
            event.type == TransactionType.TRANSFER -> "Transfer · no spending"
            event.type == TransactionType.PAYMENT -> "Card repayment · no spending"
            event.type == TransactionType.CASHBACK -> "Cashback received"
            impact(event) == null -> event.type.label
            else -> event.type.label
        }
        return ActivityRow(
            event = event, title = title, subtitle = subtitle,
            date = LedgerDates.localDate(event.effectiveInstant, this.context.zone), movement = movement,
            amount = event.money, impact = impact(event), expenseId = expense?.id, kindLabel = kindLabel,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Expense details

    fun expenseSummary(expenseId: String): ExpenseSummary? {
        val expense = snapshot.expenseById[expenseId] ?: return null
        val purchases = snapshot.eventsByExpense[expenseId].orEmpty().filter { it.type == TransactionType.PURCHASE }
        val currency = purchases.firstOrNull()?.currency ?: context.currency
        var incomplete = false

        fun inCurrency(event: LedgerEvent): Long? = when {
            event.currency == currency -> event.amountMinor
            else -> reportingAmount(event, currency).also { if (it == null) incomplete = true }
        }

        val posted = purchases.filter { it.isPosted }
        val paid = posted.sumOf { inCurrency(it) ?: 0 }
        val pendingPaid = purchases.filter { it.status == TransactionStatus.PENDING }.sumOf { inCurrency(it) ?: 0 }
        val linked = mutableListOf<LinkedEvent>()
        var corrections = 0L
        var charges = 0L
        var cashback = 0L
        var pendingCashback = 0L
        var takenBack = 0L
        var refunds = 0L

        purchases.forEach { purchase ->
            snapshot.linksTo[purchase.id].orEmpty().forEach { link ->
                val event = snapshot.eventById[link.sourceId] ?: return@forEach
                if (event.status == TransactionStatus.CANCELLED || event.status == TransactionStatus.FAILED) {
                    linked += LinkedEvent(event, link, "${event.type.label} · ${event.status.label.lowercase()}", null)
                    return@forEach
                }
                val amount = inCurrency(event) ?: 0
                val postedAmount = if (event.isPosted) amount else 0
                val signed: Long? = when (link.type) {
                    RelationshipType.CASHBACK_FOR -> {
                        if (event.isPosted) cashback += amount else pendingCashback += amount
                        -postedAmount
                    }
                    RelationshipType.REFUND_OF -> { refunds += postedAmount; -postedAmount }
                    RelationshipType.ADJUSTMENT_OF -> {
                        val s = if (event.direction == EntryDirection.DEBIT) postedAmount else -postedAmount
                        corrections += s; s
                    }
                    RelationshipType.FEE_FOR, RelationshipType.TAX_ON -> { charges += postedAmount; postedAmount }
                    else -> null
                }
                linked += LinkedEvent(event, link, linkLabel(link.type, event), signed)
                if (link.type == RelationshipType.CASHBACK_FOR) {
                    snapshot.linksTo[event.id].orEmpty().filter { it.type == RelationshipType.REVERSAL_OF }.forEach { rl ->
                        val reversal = snapshot.eventById[rl.sourceId] ?: return@forEach
                        if (reversal.status == TransactionStatus.CANCELLED || reversal.status == TransactionStatus.FAILED) return@forEach
                        val r = if (reversal.isPosted) inCurrency(reversal) ?: 0 else 0
                        takenBack += r
                        linked += LinkedEvent(reversal, rl, "Cashback taken back", r)
                    }
                }
            }
        }
        return ExpenseSummary(
            expense, purchases, currency, paid, pendingPaid, corrections, charges, cashback, pendingCashback, takenBack,
            refunds, linked.sortedBy { it.event.effectiveInstant }, incomplete,
        )
    }

    private fun linkLabel(type: RelationshipType, event: LedgerEvent): String {
        val pending = if (event.status == TransactionStatus.PENDING) " · pending" else ""
        return when (type) {
            RelationshipType.CASHBACK_FOR -> "Cashback received$pending"
            RelationshipType.REFUND_OF -> "Refund$pending"
            RelationshipType.ADJUSTMENT_OF -> "Payment correction$pending"
            RelationshipType.FEE_FOR -> "Fee$pending"
            RelationshipType.TAX_ON -> "Tax$pending"
            else -> type.label + pending
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Budgets

    fun budgetStatus(budget: Budget, today: LocalDate): BudgetStatus {
        val period = budgetPeriod(budget, today)
        val zone = runCatching { ZoneId.of(budget.timeZone) }.getOrDefault(context.zone)
        val engine = SpendingEngine(snapshot, ReportContext(budget.currency, zone))
        val impacts = engine.impactsIn(period, currency = budget.currency, zone = zone)
        val wanted = budget.categoryId?.let { snapshot.withDescendants(it) }
        var spent = 0L
        var incomplete = 0
        val lines = mutableListOf<Pair<SpendingImpact, Long?>>()
        impacts.forEach { impact ->
            if (wanted == null) {
                val s = impact.signedMinor
                if (s == null) incomplete++ else spent += s
                lines += impact to s
            } else {
                if (impact.isIncomplete) {
                    // Count it as missing only if it carries a share of this category.
                    val categories = impact.event.allocations.map { it.categoryId }
                    if (categories.any { it in wanted }) { incomplete++; lines += impact to null }
                    return@forEach
                }
                val share = engine.shares(impact).filter { it.first in wanted }.sumOf { it.second }
                if (engine.shares(impact).any { it.first in wanted }) {
                    spent += share
                    lines += impact to share
                }
            }
        }
        return BudgetStatus(budget, period, spent, incomplete, lines.sortedByDescending { it.first.event.effectiveInstant })
    }

    companion object {
        /** The budget period containing [today], anchored on the budget's start date and clipped to its end date. */
        fun budgetPeriod(budget: Budget, today: LocalDate): DateRange {
            val start = budget.startDate
            val reference = when {
                today.isBefore(start) -> start
                budget.endDate != null && today.isAfter(budget.endDate) -> budget.endDate
                else -> today
            }
            val range = when (budget.period) {
                BudgetPeriod.CUSTOM -> DateRange(start, budget.endDate ?: start)
                BudgetPeriod.WEEKLY -> {
                    val n = ChronoUnit.WEEKS.between(start, reference)
                    val s = start.plusWeeks(n)
                    DateRange(s, s.plusDays(6))
                }
                BudgetPeriod.MONTHLY, BudgetPeriod.QUARTERLY, BudgetPeriod.YEARLY -> {
                    val months = when (budget.period) { BudgetPeriod.MONTHLY -> 1L; BudgetPeriod.QUARTERLY -> 3L; else -> 12L }
                    var s = start
                    while (!s.plusMonths(months).isAfter(reference)) s = s.plusMonths(months)
                    DateRange(s, s.plusMonths(months).minusDays(1))
                }
            }
            val end = budget.endDate
            return if (end != null && range.to.isAfter(end)) DateRange(range.from, maxOf(end, range.from)) else range
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Conversions

    /**
     * Payments recorded for a schedule. Each payment is an expense of its own, so they are recognised by the title and
     * merchant they share with the schedule's template. The web app uses the same rule.
     */
    fun paymentsFor(schedule: RecurringExpense): List<LedgerEvent> {
        val template = snapshot.expenseById[schedule.expenseId]
        return snapshot.events.filter { event ->
            val expense = event.expenseId?.let { snapshot.expenseById[it] }
            event.type == TransactionType.PURCHASE && event.isLive && expense != null && (
                expense.id == schedule.expenseId ||
                    template != null && expense.platformId == template.platformId && expense.title.trim().equals(template.title.trim(), ignoreCase = true)
                )
        }.sortedByDescending { it.effectiveInstant }
    }

    /** Every currency that totals are reported in: the reporting currency, then those of active budgets. */
    fun valuationCurrencies(): List<String> =
        (listOf(context.currency) + snapshot.budgets.filter { it.isActive && !it.isArchived }.map { it.currency }).distinct()

    /** Posted spending events with no equivalent in [currency] yet. */
    fun pendingConversions(currency: String = context.currency): List<LedgerEvent> = snapshot.events
        .filter { it.isPosted && spendingSign(it) != null && reportingAmount(it, currency) == null }
        .sortedByDescending { it.effectiveInstant }
}
