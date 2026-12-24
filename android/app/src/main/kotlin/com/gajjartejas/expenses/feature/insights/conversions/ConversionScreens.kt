package com.gajjartejas.expenses.feature.insights.conversions

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CurrencyExchange
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.TaskAlt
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
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.ValuationStatus
import com.gajjartejas.expenses.core.money.Currencies
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.MoneyParser
import com.gajjartejas.expenses.core.money.ParseResult
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.LedgerIcons
import com.gajjartejas.expenses.core.ui.components.AmountField
import com.gajjartejas.expenses.core.ui.components.AmountTone
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.DetailRow
import com.gajjartejas.expenses.core.ui.components.EmptyState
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
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.SummaryCard
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberReport
import com.gajjartejas.expenses.feature.common.rememberSettings
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.feature.insights.plural
import com.gajjartejas.expenses.navigation.SaveEquivalentRoute
import java.math.BigDecimal
import java.math.RoundingMode

private fun accountName(snapshot: LedgerSnapshot, event: LedgerEvent): String =
    event.entries.firstOrNull()?.let { snapshot.sourceById[it.sourceId]?.displayName } ?: "Account"

// -------------------------------------------------------------------------------------------------
// 43 · Pending conversions

/** 43 · Pending conversions: posted spending with no value yet in the reporting currency or a budget's currency. */
@Composable
fun PendingConversionsScreen(nav: NavController) {
    val engine = rememberEngine()
    if (engine == null) { Loading(); return }
    val pendingByCurrency = rememberReport(engine.snapshot.events.size, engine) {
        engine.valuationCurrencies().associateWith { engine.pendingConversions(it) }.filterValues { it.isNotEmpty() }
    } ?: run { Loading(); return }
    val pending = pendingByCurrency.values.flatten()
    val reporting = engine.context.currency
    val currencyNames = pendingByCurrency.keys.ifEmpty { setOf(reporting) }.joinToString(" or ")
    val snapshot = engine.snapshot

    LedgerScaffold(
        title = "Pending conversions",
        context = if (pending.isEmpty()) "Every posted amount has a value in $reporting"
        else "${plural(pending.size, "value")} missing in $currencyNames",
        onBack = { nav.popBackStack() },
    ) {
        if (pending.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Icons.Outlined.TaskAlt, "All conversions are complete",
                    "Spending totals and budgets include every posted amount.",
                )
            }
            return@LedgerScaffold
        }
        item(key = "info") {
            InfoBanner(
                "The account already reflects each posting in its own currency. Totals and budgets in $currencyNames " +
                    "are marked incomplete until you save a value.",
                icon = Icons.Outlined.Info,
            )
        }
        pendingByCurrency.forEach { (currency, events) -> item(key = "rows-$currency") {
            if (pendingByCurrency.size > 1) SectionHeader("Needs a value in $currency")
            LongGroup(events) { event ->
                    val row = remember(engine, event) { engine.row(event) }
                    LedgerRow(
                        title = row.title,
                        subtitle = "${accountName(snapshot, event)} · Posted ${LedgerDates.day(row.date)}",
                        icon = LedgerIcons.transaction(event.type),
                        amount = MoneyFormatter.format(event.money),
                        amountTone = if (event.direction == com.gajjartejas.expenses.core.model.EntryDirection.CREDIT) AmountTone.CREDIT else AmountTone.NEUTRAL,
                        amountLabel = "Needs $currency",
                        onClick = { nav.navigate(SaveEquivalentRoute(event.id, currency)) },
                        accessibilityLabel = "${row.title}, ${MoneyFormatter.format(event.money)} from ${accountName(snapshot, event)}, " +
                            "posted ${LedgerDates.day(row.date)}, needs a value in $currency",
                    )
            }
        } }
    }
}

// -------------------------------------------------------------------------------------------------
// 44 · Save equivalent

/** The implied rate in reporting-currency major units per original major unit, e.g. 85 for ₹850 / US$10. */
fun impliedRate(originalMinor: Long, originalCurrency: String, equivalentMinor: Long, currency: String): BigDecimal? {
    if (originalMinor <= 0 || equivalentMinor <= 0) return null
    val original = BigDecimal.valueOf(originalMinor).movePointLeft(Currencies.fractionDigits(originalCurrency))
    val equivalent = BigDecimal.valueOf(equivalentMinor).movePointLeft(Currencies.fractionDigits(currency))
    return equivalent.divide(original, 6, RoundingMode.HALF_UP).stripTrailingZeros()
}

/** 44 · Save INR equivalent: completes the original period's totals for a foreign posting without moving money. */
@Composable
fun SaveEquivalentScreen(nav: NavController, transactionId: String, targetCurrency: String? = null) {
    val engine = rememberEngine()
    val settings = rememberSettings()
    val submitter = rememberSubmitter()
    if (engine == null) { Loading(); return }
    val currency = targetCurrency ?: settings.reportingCurrency
    val snapshot = engine.snapshot
    val event = snapshot.eventById[transactionId]
    val title = "Save $currency equivalent"
    if (event == null) {
        LedgerScaffold(title = title, onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.CurrencyExchange, "Posting not found", "It may have been removed.") }
        }
        return
    }
    val saved = event.valuations.firstOrNull { it.currency == currency && it.status == ValuationStatus.SAVED }
    val bankConversion = event.conversion?.takeIf { it.convertedCurrency == currency }
    var amountText by rememberSaveable {
        mutableStateOf(
            saved?.equivalentMinor?.let { MoneyFormatter.toInput(it, currency) }
                ?: bankConversion?.let { MoneyFormatter.toInput(it.convertedAmountMinor, currency) }
                ?: "",
        )
    }
    var attempted by rememberSaveable { mutableStateOf(false) }
    val row = engine.row(event)
    val sameCurrency = event.currency == currency
    val parsed = MoneyParser.parse(amountText, currency)
    val minor = (parsed as? ParseResult.Ok)?.minor
    val rate = minor?.let { impliedRate(event.amountMinor, event.currency, it, currency) }
    val colors = LedgerTheme.colors

    FormScaffold(
        title = title,
        onBack = { nav.popBackStack() },
        context = "Posted ${LedgerDates.day(row.date)} · counts in ${LedgerDates.month(row.date)}",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    if (saved != null) "Update value" else "Save value",
                    enabled = !sameCurrency,
                    busy = submitter.busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        attempted = true
                        val value = minor ?: return@PrimaryButton
                        submitter.run({ ledger.write { saveEquivalent(event.id, currency, value) } }) { nav.popBackStack() }
                    },
                )
            }
        },
    ) {
        SummaryCard {
            Text("Original amount", style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
            FitText(MoneyFormatter.format(event.money), MaterialTheme.typography.displaySmall)
            Text("${row.title} · ${event.currency}", style = MaterialTheme.typography.bodyMedium, color = colors.onSummarySurfaceVariant)
        }
        RowGroup {
            DetailRow("Account", accountName(snapshot, event))
            GroupDivider()
            DetailRow("Posting date", LedgerDates.day(row.date))
            GroupDivider()
            DetailRow("Reporting period", LedgerDates.month(row.date))
            GroupDivider()
            DetailRow("Type", event.type.label)
            if (saved?.equivalentMinor != null) {
                GroupDivider()
                DetailRow("Saved value", MoneyFormatter.format(saved.equivalentMinor, currency))
            }
        }
        if (sameCurrency) {
            InfoBanner("This posting is already in $currency, so it needs no conversion.", icon = Icons.Outlined.Info)
            return@FormScaffold
        }
        AmountField(
            amountText, { amountText = it }, currency, "$currency equivalent",
            error = if (attempted || amountText.isNotBlank()) (parsed as? ParseResult.Error)?.message else null,
            supporting = when {
                rate != null -> "Implied rate: ${rate.toPlainString()} $currency per ${event.currency}"
                bankConversion != null -> "Bank conversion: ${MoneyFormatter.format(bankConversion.convertedAmountMinor, currency)}"
                else -> "The value you paid or would report for this posting"
            },
        )
        InfoBanner(
            "Saving this completes the original period’s totals. It creates no account movement.",
            icon = Icons.Outlined.Info,
        )
    }
}
