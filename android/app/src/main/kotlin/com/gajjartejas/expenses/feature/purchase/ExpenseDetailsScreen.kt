package com.gajjartejas.expenses.feature.purchase

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import com.gajjartejas.expenses.core.model.EntityType
import com.gajjartejas.expenses.core.model.TransactionStatus
import com.gajjartejas.expenses.core.money.LineMath
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.money.SignStyle
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.LedgerIcons
import com.gajjartejas.expenses.core.ui.components.AmountTone
import com.gajjartejas.expenses.core.ui.components.DetailRow
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.FitText
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.SummaryCard
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.feature.accounts.ActionChips
import com.gajjartejas.expenses.feature.accounts.ChipAction
import com.gajjartejas.expenses.feature.common.RecordBadge
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.navigation.ArchiveExpenseRoute
import com.gajjartejas.expenses.navigation.AttachmentsRoute
import com.gajjartejas.expenses.navigation.AuditHistoryRoute
import com.gajjartejas.expenses.navigation.CatalogItemRoute
import com.gajjartejas.expenses.navigation.EditExpenseRoute
import com.gajjartejas.expenses.navigation.LinkCashbackRoute
import com.gajjartejas.expenses.navigation.RecordCashbackRoute
import com.gajjartejas.expenses.navigation.RecordRefundRoute
import com.gajjartejas.expenses.navigation.RelatedTransactionsRoute
import com.gajjartejas.expenses.navigation.TransactionDetailsRoute

/** 16 · Expense details: what was paid, the items, and the credits linked to the purchase. */
@Composable
fun ExpenseDetailsScreen(nav: NavController, expenseId: String) {
    val engine = rememberEngine()
    val submitter = rememberSubmitter()
    var menu by remember { mutableStateOf(false) }
    if (engine == null) { Loading(); return }
    val summary = remember(engine, expenseId) { engine.expenseSummary(expenseId) }
    if (summary == null) {
        LedgerScaffold("Expense", onBack = { nav.popBackStack() }) {
            item { EmptyState(Icons.Outlined.Inventory2, "This expense no longer exists", "It may have been removed.") }
        }
        return
    }
    val snapshot = engine.snapshot
    val expense = summary.expense
    val purchase = summary.purchases.firstOrNull()
    val currency = summary.currency
    val merchant = expense.platformId?.let { snapshot.platformById[it]?.name }
    val entry = purchase?.entries?.firstOrNull()
    val credit = LedgerTheme.colors.credit
    fun fmt(minor: Long, sign: SignStyle = SignStyle.NEGATIVE_ONLY) = MoneyFormatter.format(minor, currency, sign)

    val actions = buildList {
        if (purchase != null) {
            add(ChipAction("Record cashback", Icons.Outlined.Redeem) { nav.navigate(RecordCashbackRoute(purchase.id)) })
            add(ChipAction("Link cashback", Icons.Outlined.Link) { nav.navigate(LinkCashbackRoute(purchaseId = purchase.id)) })
            add(ChipAction("Record refund", Icons.AutoMirrored.Outlined.Undo) { nav.navigate(RecordRefundRoute(purchase.id)) })
        }
        add(ChipAction("Attachments", Icons.Outlined.AttachFile) { nav.navigate(AttachmentsRoute("EXPENSE", expenseId)) })
    }

    LedgerScaffold(
        title = expense.title,
        context = listOfNotNull(merchant, LedgerDates.day(expense.date)).joinToString(" · "),
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        actions = {
            IconButton(onClick = { nav.navigate(EditExpenseRoute(expenseId)) }) { Icon(Icons.Outlined.Edit, contentDescription = "Edit expense") }
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More actions") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (purchase != null) {
                    DropdownMenuItem(text = { Text("Related transactions") }, leadingIcon = { Icon(Icons.Outlined.Link, null) }, onClick = { menu = false; nav.navigate(RelatedTransactionsRoute(purchase.id)) })
                    DropdownMenuItem(text = { Text("Payment details") }, leadingIcon = { Icon(LedgerIcons.transaction(purchase.type), null) }, onClick = { menu = false; nav.navigate(TransactionDetailsRoute(purchase.id)) })
                }
                DropdownMenuItem(text = { Text("Audit history") }, leadingIcon = { Icon(Icons.Outlined.History, null) }, onClick = { menu = false; nav.navigate(AuditHistoryRoute(EntityType.EXPENSE, expenseId)) })
                if (expense.isArchived) {
                    DropdownMenuItem(text = { Text("Restore expense") }, leadingIcon = { Icon(Icons.Outlined.Unarchive, null) }, onClick = {
                        menu = false
                        submitter.run({ ledger.records { setExpenseArchived(expenseId, false) } }) { submitter.message("Expense restored") }
                    })
                } else {
                    DropdownMenuItem(text = { Text("Archive expense") }, leadingIcon = { Icon(Icons.Outlined.Archive, null) }, onClick = { menu = false; nav.navigate(ArchiveExpenseRoute(expenseId)) })
                }
            }
        },
    ) {
        if (expense.isArchived) item { InfoBanner("Archived: hidden from browsing. Its posted payments still count in balances and reports.", icon = Icons.Outlined.Archive) }
        item {
            SummaryCard {
                Text("Net cost", style = MaterialTheme.typography.labelLarge, color = LedgerTheme.colors.onSummarySurfaceVariant)
                FitText(fmt(summary.netCostMinor), MaterialTheme.typography.displaySmall)
                SummaryLine("Paid", fmt(summary.paidMinor))
                if (summary.correctionsMinor != 0L) SummaryLine("Corrections", fmt(summary.correctionsMinor, SignStyle.ALWAYS))
                if (summary.chargesMinor != 0L) SummaryLine("Fees and tax", fmt(summary.chargesMinor, SignStyle.ALWAYS))
                if (summary.cashbackMinor != 0L) SummaryLine("Cashback received", fmt(-summary.cashbackMinor), credit)
                if (summary.takenBackMinor != 0L) SummaryLine("Cashback taken back", fmt(summary.takenBackMinor, SignStyle.ALWAYS))
                if (summary.refundsMinor != 0L) SummaryLine("Refunds", fmt(-summary.refundsMinor), credit)
                if (summary.pendingPaidMinor != 0L) SummaryLine("Pending payment", fmt(summary.pendingPaidMinor))
                if (summary.pendingCashbackMinor != 0L) SummaryLine("Pending cashback (not yet counted)", fmt(summary.pendingCashbackMinor))
                if (summary.incomplete) Text("Some linked amounts are in another currency and are not included.", style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            ActionChips(actions)
        }
        item { SectionHeader("Items") }
        if (expense.lines.isEmpty()) {
            item { InfoBanner("Saved without item lines.") }
        } else {
            item {
                RowGroup {
                    expense.lines.forEachIndexed { i, line ->
                        if (i > 0) GroupDivider()
                        val item = snapshot.itemById[line.itemId]
                        LedgerRow(
                            title = item?.name ?: "Item",
                            subtitle = listOfNotNull(
                                "${LineMath.formatQuantity(line.quantity)} × ${line.unitPriceMinor?.let { MoneyFormatter.format(it, line.currency ?: currency) } ?: "—"}",
                                line.discountMinor?.takeIf { it > 0 }?.let { "− ${MoneyFormatter.format(it, line.currency ?: currency)} discount" },
                                item?.category?.label,
                                item?.catalogCategoryIds?.firstOrNull()?.let(snapshot::categoryName),
                            ).joinToString(" · "),
                            leading = { RecordBadge(item?.let(snapshot::iconOf), Icons.Outlined.Inventory2, snapshot) },
                            amount = line.lineTotalMinor?.let { MoneyFormatter.format(it, line.currency ?: currency) },
                            onClick = item?.let { { nav.navigate(CatalogItemRoute(it.id)) } },
                        )
                    }
                    GroupDivider()
                    DetailRow("Items total", MoneyFormatter.format(expense.lines.sumOf { it.lineTotalMinor ?: 0 }, currency))
                }
            }
        }
        if (purchase != null) {
            item { SectionHeader("Payment") }
            item {
                RowGroup {
                    DetailRow("Account", entry?.let { snapshot.sourceById[it.sourceId]?.displayName } ?: "—")
                    GroupDivider()
                    DetailRow("Paid via", entry?.methodId?.let { snapshot.methodById[it]?.name } ?: "Not recorded")
                    GroupDivider()
                    DetailRow("Status", purchase.status.label + (purchase.postedDate?.let { " · ${LedgerDates.day(LedgerDates.localDate(it, engine.context.zone))}" } ?: ""))
                    if (entry != null && entry.currency != purchase.currency) {
                        GroupDivider()
                        DetailRow("Billed", MoneyFormatter.format(entry.money))
                    }
                    GroupDivider()
                    val shares = purchase.allocations
                    DetailRow(
                        "Categories",
                        if (shares.isEmpty()) "Uncategorized" else shares.joinToString("\n") { "${snapshot.categoryPath(it.categoryId)} ${MoneyFormatter.format(it.amountMinor, it.currency)}" },
                    )
                    GroupDivider()
                    DetailRow("Necessity", expense.classification?.necessity?.label ?: "Not set")
                    GroupDivider()
                    DetailRow("Subscription", when (expense.isSubscription) { null -> "Not set"; true -> "Yes"; false -> "No" })
                    if (!expense.description.isNullOrBlank()) { GroupDivider(); DetailRow("Description", expense.description) }
                }
            }
        }
        item { SectionHeader("Linked credits and events") }
        if (summary.linked.isEmpty()) {
            item { InfoBanner("No cashback, refunds or corrections are linked yet.") }
        } else {
            item {
                RowGroup {
                    summary.linked.forEachIndexed { i, linked ->
                        if (i > 0) GroupDivider()
                        val signed = linked.signedEffectMinor
                        val isCredit = (signed ?: 0) < 0
                        LedgerRow(
                            title = linked.label,
                            subtitle = listOfNotNull(
                                LedgerDates.day(LedgerDates.localDate(linked.event.effectiveInstant, engine.context.zone)),
                                linked.event.entries.firstOrNull()?.let { snapshot.sourceById[it.sourceId]?.name },
                                if (linked.event.status == TransactionStatus.PENDING) "not yet counted" else null,
                            ).joinToString(" · "),
                            icon = LedgerIcons.transaction(linked.event.type),
                            iconContainer = if (isCredit) LedgerTheme.colors.creditContainer else null,
                            iconTint = if (isCredit) credit else null,
                            amount = signed?.let { fmt(it, SignStyle.ALWAYS) } ?: MoneyFormatter.format(linked.event.money),
                            amountTone = when {
                                linked.event.status != TransactionStatus.POSTED -> AmountTone.MUTED
                                isCredit -> AmountTone.CREDIT
                                else -> AmountTone.NEUTRAL
                            },
                            amountLabel = "Net cost effect",
                            onClick = { nav.navigate(TransactionDetailsRoute(linked.event.id)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryLine(label: String, value: String, color: androidx.compose.ui.graphics.Color? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = LedgerTheme.colors.onSummarySurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = color ?: LedgerTheme.colors.onSummarySurface)
    }
}
