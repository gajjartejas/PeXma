package com.example.expenses.feature.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.example.expenses.core.model.EntryDirection
import com.example.expenses.core.model.LedgerEvent
import com.example.expenses.core.model.RelationshipType
import com.example.expenses.core.model.TransactionStatus
import com.example.expenses.core.model.TransactionType
import com.example.expenses.core.money.MoneyFormatter
import com.example.expenses.core.money.ParseResult
import com.example.expenses.core.money.SignStyle
import com.example.expenses.core.time.LedgerDates
import com.example.expenses.core.ui.LedgerIcons
import com.example.expenses.core.ui.components.AmountTone
import com.example.expenses.core.ui.components.ChoiceChips
import com.example.expenses.core.ui.components.EmptyState
import com.example.expenses.core.ui.components.LedgerRow
import com.example.expenses.core.ui.components.LedgerScaffold
import com.example.expenses.core.ui.components.Option
import com.example.expenses.core.ui.theme.LedgerTheme
import com.example.expenses.data.LedgerSnapshot
import com.example.expenses.reporting.SpendingEngine
import java.time.LocalDate
import java.time.ZoneId

/*
 * Helpers shared by the transaction, cashback, refund and expense-maintenance screens (17–21, 30–35).
 * Read-only calculations here mirror the ledger writer's rules so forms can explain a limit before saving.
 */

/** Pending and posted events still count; failed and cancelled ones do not. */
internal val LedgerEvent.isLive: Boolean
    get() = status != TransactionStatus.CANCELLED && status != TransactionStatus.FAILED

/** A purchase's display name: its expense title, else the bank description. */
internal fun LedgerSnapshot.purchaseTitle(event: LedgerEvent): String =
    effectiveExpense(event)?.title ?: event.description ?: event.type.label

internal fun LedgerSnapshot.merchantName(event: LedgerEvent): String? =
    effectiveExpense(event)?.platformId?.let { platformById[it]?.name }

/** “HDFC Savings”, or several accounts joined for two-sided events. */
internal fun LedgerSnapshot.accountText(event: LedgerEvent): String =
    event.entries.joinToString(" → ") { sourceById[it.sourceId]?.displayName ?: "Account" }.ifEmpty { "No account" }

internal fun LedgerSnapshot.primarySourceId(event: LedgerEvent): String? = event.entries.firstOrNull()?.sourceId

internal fun localDay(event: LedgerEvent, zone: ZoneId): LocalDate = LedgerDates.localDate(event.effectiveInstant, zone)

/** Purchase amount after posted corrections: debit corrections add, credit corrections subtract. */
internal fun LedgerSnapshot.currentPaid(purchase: LedgerEvent): Long =
    purchase.amountMinor + corrections(purchase).filter { it.isPosted }.sumOf { c ->
        if (c.direction == EntryDirection.DEBIT) c.amountMinor else -c.amountMinor
    }

internal fun LedgerSnapshot.corrections(purchase: LedgerEvent): List<LedgerEvent> =
    linksTo[purchase.id].orEmpty().filter { it.type == RelationshipType.ADJUSTMENT_OF }
        .mapNotNull { eventById[it.sourceId] }.sortedBy { it.effectiveInstant }

/** Pending and posted refunds already linked to the purchase. */
internal fun LedgerSnapshot.refundedTotal(purchase: LedgerEvent): Long =
    linksTo[purchase.id].orEmpty().filter { it.type == RelationshipType.REFUND_OF }
        .mapNotNull { eventById[it.sourceId] }.filter { it.isLive }.sumOf { it.amountMinor }

/** Reversals of a cashback credit that are not failed or cancelled. */
internal fun LedgerSnapshot.reversalsOf(cashback: LedgerEvent): List<LedgerEvent> =
    linksTo[cashback.id].orEmpty().filter { it.type == RelationshipType.REVERSAL_OF }
        .mapNotNull { eventById[it.sourceId] }.filter { it.isLive }.sortedBy { it.effectiveInstant }

/** The purchase a cashback credit is linked to, if any. */
internal fun LedgerSnapshot.linkedPurchaseOf(cashback: LedgerEvent): LedgerEvent? =
    linksFrom[cashback.id].orEmpty().firstOrNull { it.type == RelationshipType.CASHBACK_FOR }?.let { eventById[it.targetId] }

/** Text a user might type to find a purchase: title, description, merchant, items and account. */
internal fun LedgerSnapshot.purchaseSearchText(event: LedgerEvent): String = buildString {
    fun add(s: String?) { if (!s.isNullOrBlank()) append(s.lowercase()).append(' ') }
    val expense = effectiveExpense(event)
    add(expense?.title); add(expense?.description); add(event.description); add(event.notes)
    expense?.platformId?.let { add(platformById[it]?.name) }
    expense?.lines?.forEach { add(itemById[it.itemId]?.name); add(itemById[it.itemId]?.company) }
    event.entries.forEach { add(sourceById[it.sourceId]?.name) }
}

/** Purchases (not failed or cancelled) matching every word of [query], newest first. A blank query lists them all. */
internal fun LedgerSnapshot.searchPurchases(query: String, limit: Int = 40): List<LedgerEvent> {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return events.asSequence()
        .filter { it.type == TransactionType.PURCHASE && it.isLive }
        .filter { e -> words.isEmpty() || purchaseSearchText(e).let { text -> words.all { it in text } } }
        .sortedWith(compareByDescending<LedgerEvent> { it.effectiveInstant }.thenBy { it.id })
        .take(limit)
        .toList()
}

/** Accounts that can receive a new entry; [currency] narrows to one currency, [keep] keeps a current choice. */
internal fun LedgerSnapshot.usableSourceOptions(currency: String? = null, keep: String? = null): List<Option<String>> =
    sources.filter { (it.isUsable && (currency == null || it.currency == currency)) || it.id == keep }
        .map { Option(it.id, "${it.displayName} · ${it.currency}") }

/** Movement text as Activity shows it: money in carries “+”. */
internal fun movementText(event: LedgerEvent): String = when (event.direction) {
    EntryDirection.CREDIT -> MoneyFormatter.format(event.money, SignStyle.ALWAYS)
    else -> MoneyFormatter.format(event.money)
}

internal fun movementTone(event: LedgerEvent): AmountTone = when {
    event.status == TransactionStatus.PENDING -> AmountTone.MUTED
    !event.isLive -> AmountTone.MUTED
    event.direction == EntryDirection.CREDIT -> AmountTone.CREDIT
    else -> AmountTone.NEUTRAL
}

internal fun movementLabel(event: LedgerEvent): String = when {
    event.status != TransactionStatus.POSTED -> event.status.label
    event.direction == EntryDirection.CREDIT -> "Received"
    event.direction == EntryDirection.DEBIT -> "Paid"
    else -> "Moved"
}

/** The signed spending effect text for an event: “−₹5”, “+₹1,398”, “Needs ₹ value” or “No spending impact”. */
internal fun SpendingEngine.effectText(event: LedgerEvent): String {
    val impact = impact(event) ?: return "No spending impact"
    val signed = impact.signedMinor ?: return "Needs ${context.currency} value"
    return MoneyFormatter.format(signed, context.currency, SignStyle.ALWAYS)
}

/** Parses an amount field; returns minor units or the message to show. */
internal fun parseAmount(text: String, currency: String): Pair<Long?, String?> =
    when (val r = com.example.expenses.core.money.MoneyParser.parse(text, currency)) {
        is ParseResult.Ok -> r.minor to null
        is ParseResult.Error -> null to r.message
    }

/** A ledger event as a row: icon, title, date with account and the movement amount. */
@Composable
internal fun EventRow(
    engine: SpendingEngine,
    event: LedgerEvent,
    zone: ZoneId,
    modifier: Modifier = Modifier,
    subtitlePrefix: String? = null,
    amountLabel: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val snapshot = engine.snapshot
    val colors = LedgerTheme.colors
    val credit = event.direction == EntryDirection.CREDIT && event.isLive
    val title = engine.row(event).title.let { if (event.type == TransactionType.PURCHASE) snapshot.purchaseTitle(event) else it }
    val subtitle = listOfNotNull(subtitlePrefix, LedgerDates.day(localDay(event, zone)), snapshot.accountText(event)).joinToString(" · ")
    val label = amountLabel ?: movementLabel(event)
    LedgerRow(
        title = title,
        subtitle = subtitle,
        icon = LedgerIcons.transaction(event.type),
        iconContainer = if (credit) colors.creditContainer else null,
        iconTint = if (credit) colors.credit else null,
        amount = movementText(event),
        amountTone = movementTone(event),
        amountLabel = label,
        trailing = trailing,
        onClick = onClick,
        modifier = modifier,
        accessibilityLabel = "$title, $subtitle, ${MoneyFormatter.format(event.money, SignStyle.NONE)} ${label.lowercase()}",
    )
}

/** A selectable row with a check mark, for choosing one record from a list. */
@Composable
internal fun SelectableEventRow(
    engine: SpendingEngine,
    event: LedgerEvent,
    zone: ZoneId,
    selected: Boolean,
    onSelect: () -> Unit,
    subtitlePrefix: String? = null,
    amountLabel: String? = null,
) {
    EventRow(
        engine, event, zone,
        modifier = Modifier.semantics { this.selected = selected; role = Role.RadioButton },
        subtitlePrefix = subtitlePrefix,
        amountLabel = amountLabel,
        trailing = { SelectionMark(selected) },
        onClick = onSelect,
    )
}

@Composable
internal fun SelectionMark(selected: Boolean) {
    Icon(
        if (selected) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
        contentDescription = if (selected) "Selected" else null,
        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        modifier = Modifier.size(22.dp),
    )
}

/** A navigation row for secondary actions on a details screen. */
@Composable
internal fun ActionRow(title: String, icon: ImageVector, onClick: () -> Unit, subtitle: String? = null) {
    LedgerRow(
        title = title,
        subtitle = subtitle,
        icon = icon,
        onClick = onClick,
        trailing = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
    )
}

/** One entry in an actions list on a details screen. */
internal data class ScreenAction(val title: String, val icon: ImageVector, val subtitle: String? = null, val onClick: () -> Unit)

@Composable
internal fun ActionGroup(actions: List<ScreenAction>) {
    if (actions.isEmpty()) return
    com.example.expenses.core.ui.components.RowGroup {
        actions.forEachIndexed { i, a ->
            if (i > 0) com.example.expenses.core.ui.components.GroupDivider()
            ActionRow(a.title, a.icon, a.onClick, a.subtitle)
        }
    }
}

/** Posted or Pending, shown as check-mark chips. */
@Composable
internal fun PostingStatusChips(posted: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Status", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ChoiceChips(
            options = listOf(true, false),
            selected = setOf(posted),
            label = { if (it) TransactionStatus.POSTED.label else TransactionStatus.PENDING.label },
            onToggle = onChange,
        )
    }
}

/** A small label above a value, for summary cards. */
@Composable
internal fun SummaryFigure(label: String, value: String, modifier: Modifier = Modifier, tone: AmountTone? = null) {
    val colors = LedgerTheme.colors
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant)
        Text(
            value, style = MaterialTheme.typography.bodyLarge,
            color = if (tone == AmountTone.CREDIT) colors.credit else colors.onSummarySurface,
        )
    }
}

@Composable
internal fun SummaryPair(first: Pair<String, String>, second: Pair<String, String>, secondTone: AmountTone? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
        SummaryFigure(first.first, first.second, Modifier.weight(1f))
        SummaryFigure(second.first, second.second, Modifier.weight(1f), secondTone)
    }
}

/** The purchase a form acts on: title, amount, date, account and merchant on the summary surface. */
@Composable
internal fun PurchaseSummaryCard(
    engine: SpendingEngine,
    purchase: LedgerEvent,
    label: String = "Purchase",
    amountMinor: Long = purchase.amountMinor,
    extra: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {},
) {
    val snapshot = engine.snapshot
    val colors = LedgerTheme.colors
    com.example.expenses.core.ui.components.SummaryCard {
        Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
        Text(snapshot.purchaseTitle(purchase), style = MaterialTheme.typography.titleMedium, color = colors.onSummarySurface)
        Text(MoneyFormatter.format(amountMinor, purchase.currency), style = MaterialTheme.typography.displaySmall, color = colors.onSummarySurface)
        SummaryPair(
            "Date" to LedgerDates.day(localDay(purchase, engine.context.zone)),
            "Account" to snapshot.accountText(purchase),
        )
        snapshot.merchantName(purchase)?.let { SummaryFigure("Merchant", it, Modifier.padding(top = 4.dp)) }
        extra()
    }
}

/** Shown when a route points at a record that no longer exists or has the wrong type. */
@Composable
internal fun MissingRecord(nav: NavController, title: String, body: String) {
    LedgerScaffold(title = title, onBack = { nav.popBackStack() }) {
        item { EmptyState(Icons.Outlined.SearchOff, "Not available", body) }
    }
}
