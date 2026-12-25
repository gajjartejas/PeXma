package com.gajjartejas.expenses.feature.transactions

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.ShoppingBag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.money.LineMath
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.components.AmountField
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.DateField
import com.gajjartejas.expenses.core.ui.components.FormScaffold
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.PairedFields
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.feature.accounts.usableSources
import com.gajjartejas.expenses.feature.common.Choice
import com.gajjartejas.expenses.feature.common.ChooseField
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberSettings
import com.gajjartejas.expenses.feature.common.rememberStableId
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.feature.common.today
import com.gajjartejas.expenses.ledger.Posting
import com.gajjartejas.expenses.ledger.RefundDraft

/** 35 · Record refund: money returned for a purchase, optionally for one returned item. */
@Composable
fun RecordRefundScreen(nav: NavController, purchaseId: String) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val settings = rememberSettings()
    val submitter = rememberSubmitter()
    val today = today()
    val txId = rememberStableId()
    val entryId = rememberStableId("entry")
    val linkId = rememberStableId("link")
    var sourceChoice by rememberSaveable { mutableStateOf<String?>(null) }
    var amountText by rememberSaveable { mutableStateOf("") }
    var lineIndex by rememberSaveable { mutableIntStateOf(-1) }
    var reason by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf(today) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val purchase = snapshot.eventById[purchaseId]?.takeIf { it.type == TransactionType.PURCHASE }
    if (purchase == null) { MissingRecord(nav, "Record refund", "This purchase no longer exists."); return }
    val currency = purchase.currency
    val paid = snapshot.currentPaid(purchase)
    val refunded = snapshot.refundedTotal(purchase)
    val refundable = (paid - refunded).coerceAtLeast(0)
    val lines = snapshot.effectiveExpense(purchase)?.lines.orEmpty()
        .filter { it.lineTotalMinor != null && (it.currency == null || it.currency == currency) }
    val sources = snapshot.usableSources(currency = currency)
    val purchaseSource = snapshot.primarySourceId(purchase)?.takeIf { id -> sources.any { it.id == id } }
    val sourceId = sourceChoice?.takeIf { id -> sources.any { it.id == id } } ?: purchaseSource ?: sources.firstOrNull()?.id
    val (parsed, parseError) = parseAmount(amountText, currency)
    val amountError = parseError ?: parsed?.takeIf { it > refundable }?.let { "Only ${MoneyFormatter.format(refundable, currency)} can still be refunded" }
    val amount = parsed?.takeIf { amountError == null }

    FormScaffold(
        title = "Record refund",
        onBack = { nav.popBackStack() },
        context = "Money returned for a purchase",
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                PrimaryButton(
                    "Record refund",
                    enabled = refundable > 0,
                    busy = submitter.busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        attempted = true
                        if (amount == null || sourceId == null) return@PrimaryButton
                        val instant = LedgerDates.instantFor(date, settings.zone, container.clock.now())
                        val draft = RefundDraft(
                            transactionId = txId, entryId = entryId, linkId = linkId, purchaseId = purchase.id,
                            amountMinor = amount, sourceId = sourceId, posting = Posting.posted(instant),
                            description = reason.trim().ifEmpty { null },
                        )
                        submitter.run({ ledger.write { recordRefund(draft) } }) { nav.popBackStack() }
                    },
                )
            }
        },
    ) {
        PurchaseSummaryCard(engine, purchase, label = "Purchase · amount paid", amountMinor = paid) {
            SummaryPair(
                "Already refunded" to MoneyFormatter.format(refunded, currency),
                "Still refundable" to MoneyFormatter.format(refundable, currency),
            )
        }
        if (refundable == 0L) InfoBanner("This purchase has already been refunded in full.")

        if (lines.isNotEmpty()) {
            SectionHeader("Returned item")
            RowGroup {
                LedgerRow(
                    title = "Custom amount",
                    subtitle = "Enter what was refunded",
                    icon = Icons.Outlined.EditNote,
                    trailing = { SelectionMark(lineIndex == -1) },
                    onClick = { lineIndex = -1 },
                    modifier = Modifier.semantics { selected = lineIndex == -1; role = Role.RadioButton },
                )
                lines.forEachIndexed { i, line ->
                    val name = snapshot.itemById[line.itemId]?.name ?: "Item"
                    val total = line.lineTotalMinor ?: 0L
                    GroupDivider()
                    LedgerRow(
                        title = name,
                        subtitle = "Qty ${LineMath.formatQuantity(line.quantity)} · line total",
                        icon = Icons.Outlined.ShoppingBag,
                        amount = MoneyFormatter.format(total, currency),
                        trailing = { SelectionMark(lineIndex == i) },
                        modifier = Modifier.semantics { selected = lineIndex == i; role = Role.RadioButton },
                        onClick = {
                            lineIndex = i
                            amountText = MoneyFormatter.toInput(minOf(total, refundable), currency)
                            if (reason.isBlank() || reason.startsWith("Returned ")) reason = "Returned $name"
                        },
                    )
                }
            }
        }

        SectionHeader("Refund")
        ChooseField(
            nav, "Receiving account", Choice.ACCOUNT, sourceId, { sourceChoice = it }, currency = currency,
            placeholder = "Choose an account",
            supporting = if (sourceId != null && sourceId == purchaseSource) "Same account as the purchase" else "An account in $currency",
            error = if (sources.isEmpty()) "No usable account in $currency" else null,
        )
        PairedFields {
            AmountField(
                amountText, { amountText = it; lineIndex = -1 }, currency, "Amount", Modifier.weight(1f),
                error = if (attempted || parsed != null) amountError else null,
            )
            LedgerTextField(currency, {}, "Currency", Modifier.weight(1f), enabled = false, supporting = "Same as the purchase")
        }
        DateField("Posting date", date, { date = it })
        LedgerTextField(reason, { reason = it }, "Reason", supporting = "For example, Returned keyboard")
        InfoBanner(
            "A posted refund reduces spending in ${LedgerDates.month(date)} and lowers this purchase’s net cost. " +
                "It follows the purchase’s category proportions.",
            icon = Icons.Outlined.Info,
        )
    }
}
