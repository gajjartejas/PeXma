package com.gajjartejas.expenses.feature.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.CurrencyExchange
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.EntityType
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.TransactionStatus
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.model.ValuationStatus
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.SignStyle
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.components.AmountTone
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.DateField
import com.gajjartejas.expenses.core.ui.components.DetailRow
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.StatusPill
import com.gajjartejas.expenses.core.ui.components.SummaryCard
import com.gajjartejas.expenses.core.ui.components.color
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.feature.common.today
import com.gajjartejas.expenses.navigation.AccountDetailsRoute
import com.gajjartejas.expenses.navigation.AttachmentsRoute
import com.gajjartejas.expenses.navigation.AuditHistoryRoute
import com.gajjartejas.expenses.navigation.CorrectPaymentRoute
import com.gajjartejas.expenses.navigation.ExpenseDetailsRoute
import com.gajjartejas.expenses.navigation.LinkCashbackRoute
import com.gajjartejas.expenses.navigation.RecordCashbackRoute
import com.gajjartejas.expenses.navigation.RecordRefundRoute
import com.gajjartejas.expenses.navigation.RelatedTransactionsRoute
import com.gajjartejas.expenses.navigation.ReverseCashbackRoute
import com.gajjartejas.expenses.navigation.SaveEquivalentRoute
import com.gajjartejas.expenses.navigation.SplitCategoriesRoute
import com.gajjartejas.expenses.navigation.TransactionDetailsRoute
import com.gajjartejas.expenses.reporting.SpendingEngine
import java.time.LocalDate

/** 30 · Transaction details: one ledger event with its status, dates, entries, conversion, shares and links. */
@Composable
fun TransactionDetailsScreen(nav: NavController, transactionId: String) {
    val container = LocalAppContainer.current
    val engine = rememberEngine()
    val submitter = rememberSubmitter()
    val today = today()
    var confirmCancel by rememberSaveable { mutableStateOf(false) }
    var postDialog by rememberSaveable { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val event = snapshot.eventById[transactionId]
    if (event == null) { MissingRecord(nav, "Transaction details", "This transaction no longer exists."); return }
    val zone = engine.context.zone
    val reporting = engine.context.currency
    val row = remember(engine, event) { engine.row(event) }
    val impact = remember(engine, event) { engine.impact(event) }
    val expense = remember(engine, event) { snapshot.effectiveExpense(event) }
    val purchase = remember(engine, event) { snapshot.relatedPurchase(event)?.takeIf { it.id != event.id } }
    val auditCount by produceState<Int?>(null, engine, event.id) { value = container.ledger.audit.countAbout(EntityType.TRANSACTION, event.id) }
    val actions = transactionActions(nav, engine, event, auditCount)
    val pending = event.status == TransactionStatus.PENDING

    LedgerScaffold(
        title = "Transaction details",
        context = "${row.title} · ${event.type.label}",
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        bottomBar = if (pending) {
            {
                BottomActionBar {
                    SecondaryButton("Cancel pending", onClick = { confirmCancel = true }, modifier = Modifier.weight(1f))
                    PrimaryButton("Mark as posted", onClick = { postDialog = true }, busy = submitter.busy, icon = Icons.Outlined.TaskAlt, modifier = Modifier.weight(1f))
                }
            }
        } else null,
    ) {
        item(key = "summary") { TransactionSummary(event, zone) }
        item(key = "effect-h") { SectionHeader("Spending effect") }
        item(key = "effect") {
            RowGroup {
                DetailRow(
                    if (impact != null) "Effect on ${LedgerDates.month(localDay(event, zone))}" else "Effect",
                    engine.effectText(event),
                    valueColor = if ((impact?.signedMinor ?: 0) < 0) AmountTone.CREDIT.color() else androidx.compose.ui.graphics.Color.Unspecified,
                )
                GroupDivider()
                Text(
                    effectExplanation(engine, event),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }

        item(key = "entries-h") { SectionHeader(if (event.entries.size == 1) "Account entry" else "Account entries") }
        if (event.entries.isEmpty()) {
            item(key = "entries-none") { InfoBanner("No account entries yet. A posted event needs its entries.") }
        }
        event.entries.forEachIndexed { i, entry ->
            item(key = "entry-$i") {
                val source = snapshot.sourceById[entry.sourceId]
                RowGroup {
                    DetailRow("Account", source?.displayName ?: "Account", onClick = { nav.navigate(AccountDetailsRoute(entry.sourceId)) })
                    GroupDivider()
                    DetailRow("Direction", if (entry.direction == EntryDirection.DEBIT) "Debit · money out" else "Credit · money in")
                    GroupDivider()
                    DetailRow(
                        "Amount",
                        MoneyFormatter.format(entry.money, if (entry.direction == EntryDirection.CREDIT) SignStyle.ALWAYS else SignStyle.NEGATIVE_ONLY),
                        valueColor = if (entry.direction == EntryDirection.CREDIT && event.isLive) AmountTone.CREDIT.color() else androidx.compose.ui.graphics.Color.Unspecified,
                    )
                    if (entry.methodId != null || source?.needsPaymentMethod == true) {
                        GroupDivider()
                        DetailRow("Paid via", entry.methodId?.let { snapshot.methodById[it]?.name } ?: "Not recorded")
                    }
                }
            }
        }

        item(key = "purchase-h") { SectionHeader("Purchase") }
        item(key = "purchase") {
            RowGroup {
                DetailRow("Merchant", snapshot.merchantName(event) ?: "Not set")
                GroupDivider()
                DetailRow("Expense", expense?.title ?: "Not linked to an expense", onClick = expense?.let { e -> { nav.navigate(ExpenseDetailsRoute(e.id)) } })
                if (purchase != null) {
                    GroupDivider()
                    DetailRow(
                        "Original purchase",
                        "${snapshot.purchaseTitle(purchase)} · ${MoneyFormatter.format(purchase.money)}",
                        onClick = { nav.navigate(TransactionDetailsRoute(purchase.id)) },
                    )
                }
            }
        }

        event.conversion?.let { c ->
            item(key = "conv-h") { SectionHeader("Conversion") }
            item(key = "conv") {
                RowGroup {
                    DetailRow("Original amount", MoneyFormatter.format(c.originalAmountMinor, c.originalCurrency))
                    GroupDivider()
                    DetailRow("Converted amount", MoneyFormatter.format(c.convertedAmountMinor, c.convertedCurrency))
                    GroupDivider()
                    DetailRow("Rate", "1 ${c.originalCurrency} = ${c.exchangeRate} ${c.convertedCurrency}")
                    c.conversionDate?.let { GroupDivider(); DetailRow("Converted on", LedgerDates.day(LedgerDates.localDate(it, zone))) }
                    c.source?.let { GroupDivider(); DetailRow("Source", it) }
                }
            }
        }

        if (event.currency != reporting) {
            item(key = "val-h") { SectionHeader("$reporting value") }
            item(key = "val") { ValuationRows(engine, event) }
        }

        item(key = "shares-h") { SectionHeader("Category shares") }
        item(key = "shares") {
            RowGroup {
                if (event.allocations.isEmpty()) {
                    val labels = event.categoryLabels.joinToString { snapshot.categoryName(it) }
                    Text(
                        if (labels.isNotEmpty()) "Labelled $labels with no monetary share. An uncategorized posting still counts once toward overall spending."
                        else "No category shares. An uncategorized posting still counts once toward overall spending.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    event.allocations.forEachIndexed { i, share ->
                        if (i > 0) GroupDivider()
                        DetailRow(snapshot.categoryPath(share.categoryId), MoneyFormatter.format(share.amountMinor, share.currency))
                    }
                }
            }
        }

        item(key = "text-h") { SectionHeader("Description and notes") }
        item(key = "text") {
            RowGroup {
                DetailRow("Description", event.description ?: "None")
                GroupDivider()
                DetailRow("Notes", event.notes ?: "None")
                event.externalId?.let { GroupDivider(); DetailRow("Bank reference", it) }
            }
        }

        item(key = "actions-h") { SectionHeader("Actions") }
        item(key = "actions") { ActionGroup(actions) }
    }

    if (confirmCancel) {
        ConfirmDialog(
            title = "Cancel this pending transaction?",
            body = "It stays in history as cancelled and never changes balances or spending.",
            confirmText = "Cancel transaction",
            dismissText = "Keep it",
            onConfirm = {
                confirmCancel = false
                submitter.run({ ledger.write { cancelPending(transactionId) } }) { submitter.message("Transaction cancelled") }
            },
            onDismiss = { confirmCancel = false },
        )
    }
    if (postDialog) {
        val initial = LedgerDates.localDate(event.transactionDate, zone).let { if (it.isAfter(today)) it else today }
        MarkPostedDialog(
            initial = initial,
            onConfirm = { date ->
                postDialog = false
                val instant = LedgerDates.instantFor(date, zone, container.clock.now())
                submitter.run({ ledger.write { markPosted(transactionId, instant) } }) { submitter.message("Posted on ${LedgerDates.day(date)}") }
            },
            onDismiss = { postDialog = false },
        )
    }
}

@Composable
private fun TransactionSummary(event: LedgerEvent, zone: java.time.ZoneId) {
    val colors = LedgerTheme.colors
    val (pillContainer, pillContent) = when (event.status) {
        TransactionStatus.POSTED -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        TransactionStatus.PENDING -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }
    val credit = event.direction == EntryDirection.CREDIT && event.isLive
    SummaryCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusPill(event.status.label, container = pillContainer, content = pillContent)
            Spacer(Modifier.width(8.dp))
            Text(event.type.label, style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
        }
        Text(
            movementText(event),
            style = MaterialTheme.typography.displaySmall,
            color = if (credit) colors.credit else colors.onSummarySurface,
        )
        Text(
            "Original amount in ${event.currency} · ${movementLabel(event).lowercase()}",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSummarySurfaceVariant,
        )
        SummaryPair(
            "Transaction date" to LedgerDates.dateTime(event.transactionDate, zone),
            "Posting date" to (event.postedDate?.let { LedgerDates.dateTime(it, zone) } ?: when (event.status) {
                TransactionStatus.PENDING -> "Not posted yet"
                else -> "Never posted"
            }),
        )
    }
}

/** Reporting-currency state of a foreign-currency event: billed, saved or pending. */
@Composable
private fun ValuationRows(engine: SpendingEngine, event: LedgerEvent) {
    val currency = engine.context.currency
    val billed = event.entries.filter { it.currency == currency }
    val valuation = event.valuations.firstOrNull { it.currency == currency }
    RowGroup {
        when {
            billed.isNotEmpty() -> {
                DetailRow("Value", "${MoneyFormatter.format(billed.sumOf { it.amountMinor }, currency)} · billed amount")
            }
            valuation != null && valuation.status == ValuationStatus.SAVED && valuation.equivalentMinor != null -> {
                DetailRow("Valuation", "Saved")
                GroupDivider()
                DetailRow("Equivalent", MoneyFormatter.format(valuation.equivalentMinor, currency))
            }
            else -> {
                DetailRow("Valuation", "Pending")
                GroupDivider()
                Text(
                    "No $currency value yet. Totals for this period are a known subtotal until you save an equivalent.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }
}

private fun effectExplanation(engine: SpendingEngine, event: LedgerEvent): String {
    val impact = engine.impact(event)
    val month = LedgerDates.month(localDay(event, engine.context.zone))
    return when {
        event.status == TransactionStatus.PENDING -> "Pending: no effect on balances or spending until it posts."
        event.status == TransactionStatus.CANCELLED -> "Cancelled: never changes balances or spending."
        event.status == TransactionStatus.FAILED -> "Failed: never changes balances or spending."
        impact == null && event.type == TransactionType.TRANSFER -> "Transfer principal moves money between your accounts and adds zero spending."
        impact == null && event.type == TransactionType.PAYMENT -> "A card repayment settles the amount owed and adds zero new spending."
        impact == null -> "This ${event.type.label.lowercase()} changes the account balance but not spending."
        impact.isIncomplete -> "Counts in $month once a value in ${engine.context.currency} is saved. Until then the month shows a known subtotal."
        impact.sign < 0 -> "Reduces spending in $month, the month it was received."
        else -> "Adds to spending in $month, the month it posted."
    }
}

private fun transactionActions(nav: NavController, engine: SpendingEngine, event: LedgerEvent, auditCount: Int?): List<ScreenAction> {
    val snapshot = engine.snapshot
    val id = event.id
    val expense = snapshot.effectiveExpense(event)
    val linkCount = snapshot.linksFrom[id].orEmpty().size + snapshot.linksTo[id].orEmpty().size
    val files = event.attachmentIds.size
    return buildList {
        if (expense != null) add(ScreenAction("Open expense", Icons.AutoMirrored.Outlined.OpenInNew, expense.title) { nav.navigate(ExpenseDetailsRoute(expense.id)) })
        if (event.type == TransactionType.CASHBACK) {
            val linked = snapshot.linkedPurchaseOf(event)
            add(
                ScreenAction(
                    if (linked == null) "Link to purchase" else "Change linked purchase", Icons.Outlined.AddLink,
                    linked?.let { "Linked to ${snapshot.purchaseTitle(it)}" } ?: "Not linked yet; reduces overall spending only",
                ) { nav.navigate(LinkCashbackRoute(cashbackId = id)) },
            )
            val remaining = event.amountMinor - snapshot.reversalsOf(event).sumOf { it.amountMinor }
            if (event.isPosted && remaining > 0) {
                add(ScreenAction("Take back cashback", Icons.AutoMirrored.Outlined.Undo, "${MoneyFormatter.format(remaining, event.currency)} can still be taken back") { nav.navigate(ReverseCashbackRoute(id)) })
            }
        }
        if (event.type == TransactionType.PURCHASE && event.isLive) {
            add(ScreenAction("Record cashback", Icons.Outlined.Redeem) { nav.navigate(RecordCashbackRoute(purchaseId = id)) })
            add(ScreenAction("Record refund", Icons.AutoMirrored.Outlined.ReceiptLong) { nav.navigate(RecordRefundRoute(id)) })
            if (event.isPosted) add(ScreenAction("Correct payment", Icons.Outlined.EditNote, "Records a linked, audited correction") { nav.navigate(CorrectPaymentRoute(id)) })
            add(ScreenAction("Split categories", Icons.AutoMirrored.Outlined.CallSplit) { nav.navigate(SplitCategoriesRoute(id)) })
        }
        if (event.currency != engine.context.currency && engine.reportingAmount(event) == null) {
            add(ScreenAction("Save ${engine.context.currency} equivalent", Icons.Outlined.CurrencyExchange, "Fills the original posting period") { nav.navigate(SaveEquivalentRoute(id)) })
        }
        add(ScreenAction("Related transactions", Icons.Outlined.AccountTree, if (linkCount == 0) "No links yet" else "$linkCount link${if (linkCount == 1) "" else "s"}") { nav.navigate(RelatedTransactionsRoute(id)) })
        add(ScreenAction("Attachments", Icons.Outlined.AttachFile, if (files == 0) "None" else "$files file${if (files == 1) "" else "s"}") { nav.navigate(AttachmentsRoute("TRANSACTION", id)) })
        add(ScreenAction("Audit history", Icons.Outlined.History, if (auditCount == null) "Recorded changes" else "$auditCount change${if (auditCount == 1) "" else "s"} recorded") { nav.navigate(AuditHistoryRoute(EntityType.TRANSACTION, id)) })
    }
}

@Composable
private fun MarkPostedDialog(initial: LocalDate, onConfirm: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    var date by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mark as posted") },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Choose the day the institution posted it. Balances and spending change from that day.")
                DateField("Posting date", date, { date = it })
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(date) }) { Text("Post") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
