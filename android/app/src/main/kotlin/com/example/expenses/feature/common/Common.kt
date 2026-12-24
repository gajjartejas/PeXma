package com.example.expenses.feature.common

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.expenses.AppContainer
import com.example.expenses.LocalAppContainer
import com.example.expenses.core.model.TransactionType
import com.example.expenses.core.money.MoneyFormatter
import com.example.expenses.core.money.SignStyle
import com.example.expenses.core.time.DateRange
import com.example.expenses.core.time.LedgerDates
import com.example.expenses.core.ui.LedgerIcons
import com.example.expenses.core.ui.components.AmountTone
import com.example.expenses.core.ui.components.LedgerRow
import com.example.expenses.core.ui.components.PairedFields
import com.example.expenses.core.ui.components.SummaryCard
import com.example.expenses.core.ui.theme.LedgerTheme
import com.example.expenses.data.AppSettings
import com.example.expenses.data.userMessage
import com.example.expenses.reporting.ActivityRow
import com.example.expenses.reporting.Movement
import com.example.expenses.reporting.SpendingEngine
import com.example.expenses.reporting.SpendingTotal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
fun rememberEngine(): SpendingEngine? = LocalAppContainer.current.engine.collectAsStateWithLifecycle().value

@Composable
fun rememberSettings(): AppSettings = LocalAppContainer.current.settings.settings.collectAsStateWithLifecycle().value

@Composable
fun rememberRange(): DateRange = LocalAppContainer.current.reporting.range.collectAsStateWithLifecycle().value

@Composable
fun today(): LocalDate {
    val container = LocalAppContainer.current
    val settings = rememberSettings()
    return LedgerDates.localDate(container.clock.now(), settings.zone)
}

/**
 * The day whose budget period to show: today while the active range includes it, otherwise the end of the range.
 * Choosing October everywhere else therefore shows October's budgets too.
 */
@Composable
fun budgetReferenceDate(): LocalDate {
    val range = rememberRange()
    val today = today()
    return if (range.contains(today)) today else range.to
}

/** A stable ID for a form that survives recreation, so a retried save is applied once. */
@Composable
fun rememberStableId(vararg keys: Any?): String {
    val container = LocalAppContainer.current
    return rememberSaveable(*keys) { container.newId() }
}

/** Runs ledger writes for a screen and reports failures in its snackbar. */
@Stable
class Submitter(private val container: AppContainer, private val scope: CoroutineScope, val snackbar: SnackbarHostState) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    fun <T> run(block: suspend AppContainer.() -> Result<T>, onSuccess: (T) -> Unit = {}) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val result = container.block()
            // Callbacks navigate and touch Compose state, so always come back to the main thread.
            withContext(Dispatchers.Main.immediate) {
                busy = false
                result.onSuccess(onSuccess).onFailure { e ->
                    error = e.userMessage()
                    snackbar.showSnackbar(e.userMessage())
                }
            }
        }
    }

    fun message(text: String) { scope.launch { snackbar.showSnackbar(text) } }
}

@Composable
fun rememberSubmitter(): Submitter {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    return remember(container, scope) { Submitter(container, scope, snackbar) }
}

fun TransactionType.isCredit() = this == TransactionType.CASHBACK || this == TransactionType.REFUND

/** Activity rows show the account movement: money out plain, money in as “+” in the credit color. */
@Composable
fun ActivityRowItem(row: ActivityRow, onClick: () -> Unit, showDate: Boolean = false) {
    val colors = LedgerTheme.colors
    val credit = row.movement == Movement.IN
    val amountText = when (row.movement) {
        Movement.OUT -> MoneyFormatter.format(row.amount)
        Movement.IN -> MoneyFormatter.format(row.amount, SignStyle.ALWAYS)
        Movement.BETWEEN -> MoneyFormatter.format(row.amount)
    }
    val label = when {
        row.isPending -> "Pending"
        row.event.type == TransactionType.PURCHASE -> "Paid"
        row.event.type == TransactionType.CASHBACK -> "Cashback"
        row.event.type == TransactionType.REFUND -> "Refund"
        row.event.type == TransactionType.TRANSFER -> "Transfer"
        row.event.type == TransactionType.PAYMENT -> "Repayment"
        credit -> "Credit"
        else -> "Debit"
    }
    val subtitle = if (showDate) listOf(LedgerDates.day(row.date), row.subtitle).filter { it.isNotBlank() }.joinToString(" · ") else row.subtitle
    LedgerRow(
        title = row.title,
        subtitle = subtitle,
        icon = LedgerIcons.transaction(row.event.type),
        iconContainer = if (credit) colors.creditContainer else null,
        iconTint = if (credit) colors.credit else null,
        amount = amountText,
        amountTone = when {
            row.isPending -> AmountTone.MUTED
            credit -> AmountTone.CREDIT
            row.movement == Movement.BETWEEN -> AmountTone.MUTED
            else -> AmountTone.NEUTRAL
        },
        amountLabel = label,
        onClick = onClick,
        accessibilityLabel = buildString {
            append(row.title).append(", ")
            append(if (credit) "received " else if (row.movement == Movement.OUT) "paid " else "moved ")
            append(MoneyFormatter.format(row.amount, SignStyle.NONE)).append(", ")
            append(label).append(", ").append(LedgerDates.day(row.date))
            if (row.hasNoSpendingImpact && !row.isPending) append(", no spending impact")
        },
    )
}

/** From and To fields above the summary; tapping either opens the date range picker. */
@Composable
fun RangeFields(range: DateRange, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    PairedFields(modifier) {
        RangeField("From", range.from, onOpen, Modifier.weight(1f))
        RangeField("To", range.to, onOpen, Modifier.weight(1f))
    }
}

@Composable
private fun RangeField(label: String, date: LocalDate, onOpen: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    LaunchedEffect(interaction) { interaction.interactions.collect { if (it is PressInteraction.Release) onOpen() } }
    OutlinedTextField(
        value = LedgerDates.day(date),
        onValueChange = {},
        readOnly = true,
        label = { Text(label) },
        trailingIcon = { Icon(Icons.Outlined.CalendarMonth, contentDescription = "Choose dates") },
        singleLine = true,
        interactionSource = interaction,
        shape = MaterialTheme.shapes.extraSmall,
        modifier = modifier,
    )
}

/** The shared header figure: posted net spending for the active range and filters. */
@Composable
fun NetSpendingCard(total: SpendingTotal, label: String = "Net spending", onIncomplete: (() -> Unit)? = null) {
    val colors = LedgerTheme.colors
    SummaryCard {
        Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
        Text(
            MoneyFormatter.format(total.netMinor, total.currency),
            style = MaterialTheme.typography.displaySmall,
            color = colors.onSummarySurface,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Spent", style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant)
                Text(MoneyFormatter.format(total.chargesMinor, total.currency), style = MaterialTheme.typography.bodyLarge)
            }
            Column(Modifier.weight(1f)) {
                Text("Cashback and refunds", style = MaterialTheme.typography.labelMedium, color = colors.onSummarySurfaceVariant)
                Text(
                    if (total.creditsMinor == 0L) MoneyFormatter.format(0, total.currency) else MoneyFormatter.format(-total.creditsMinor, total.currency),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        if (total.isIncomplete) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Info, contentDescription = null, tint = colors.onSummarySurfaceVariant)
                Text(
                    if (total.incompleteCount == 1) "Incomplete: 1 posting has no value in ${total.currency} yet. The figure above is the known subtotal."
                    else "Incomplete: ${total.incompleteCount} postings have no value in ${total.currency} yet. The figure above is the known subtotal.",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSummarySurfaceVariant, modifier = Modifier.weight(1f),
                )
            }
            if (onIncomplete != null) TextButton(onClick = onIncomplete) { Text("Add missing values") }
        }
    }
}

fun <T> Set<T>.toggle(value: T): Set<T> = if (value in this) this - value else this + value
