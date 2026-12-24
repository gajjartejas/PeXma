package com.gajjartejas.expenses.feature.transactions

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.ShoppingBag
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.ConfirmDialog
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.GroupDivider
import com.gajjartejas.expenses.core.ui.components.InfoBanner
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.Loading
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.core.ui.components.SummaryCard
import com.gajjartejas.expenses.core.ui.theme.LedgerTheme
import com.gajjartejas.expenses.feature.common.rememberEngine
import com.gajjartejas.expenses.feature.common.rememberSubmitter
import com.gajjartejas.expenses.navigation.ExpenseDetailsRoute

/** 20 · Archive expense: confirm hiding an expense from browsing while its posted effects stay. */
@Composable
fun ArchiveExpenseScreen(nav: NavController, expenseId: String) {
    val engine = rememberEngine()
    val submitter = rememberSubmitter()
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val expense = snapshot.expenseById[expenseId]
    if (expense == null) { MissingRecord(nav, "Archive expense", "This expense no longer exists."); return }
    val summary = remember(engine, expenseId) { engine.expenseSummary(expenseId) }
    val merchant = expense.platformId?.let { snapshot.platformById[it]?.name }
    val colors = LedgerTheme.colors

    LedgerScaffold(
        title = if (expense.isArchived) "Archived expense" else "Archive expense",
        context = if (expense.isArchived) "Already hidden from ordinary browsing" else "Hide it from ordinary browsing",
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        bottomBar = {
            BottomActionBar {
                SecondaryButton("Cancel", onClick = { nav.popBackStack() }, modifier = Modifier.weight(0.6f))
                if (expense.isArchived) {
                    PrimaryButton(
                        "Restore expense", icon = Icons.Outlined.Unarchive, busy = submitter.busy, modifier = Modifier.weight(1f),
                        onClick = { submitter.run({ ledger.records { setExpenseArchived(expenseId, false) } }) { nav.popBackStack() } },
                    )
                } else {
                    PrimaryButton(
                        "Archive expense", icon = Icons.Outlined.Archive, busy = submitter.busy, modifier = Modifier.weight(1f),
                        onClick = {
                            submitter.run({ ledger.records { setExpenseArchived(expenseId, true) } }) {
                                // Leave the details screen too: the expense is no longer browsable.
                                if (!nav.popBackStack(ExpenseDetailsRoute(expenseId), inclusive = true)) nav.popBackStack()
                            }
                        },
                    )
                }
            }
        },
    ) {
        item(key = "summary") {
            SummaryCard {
                Text("Expense", style = MaterialTheme.typography.labelLarge, color = colors.onSummarySurfaceVariant)
                Text(expense.title, style = MaterialTheme.typography.titleLarge, color = colors.onSummarySurface)
                SummaryPair("Date" to LedgerDates.day(expense.date), "Merchant" to (merchant ?: "Not set"))
                if (summary != null) {
                    SummaryPair(
                        "Amount paid" to MoneyFormatter.format(summary.currentPaidMinor, summary.currency),
                        "Net cost" to MoneyFormatter.format(summary.netCostMinor, summary.currency),
                    )
                }
            }
        }
        item(key = "what-h") { SectionHeader("What happens") }
        item(key = "what") {
            RowGroup {
                LedgerRow(
                    "Hidden from browsing",
                    subtitle = "Leaves Expenses, Activity and search, together with its linked rewards and refunds.",
                    icon = Icons.Outlined.VisibilityOff,
                )
                GroupDivider()
                LedgerRow(
                    "Totals stay the same",
                    subtitle = "Posted effects remain in account balances, budgets and reports.",
                    icon = Icons.Outlined.Insights,
                )
                GroupDivider()
                LedgerRow(
                    "Restore at any time",
                    subtitle = "Find it in Archived expenses. Restoring keeps the original posting.",
                    icon = Icons.Outlined.Unarchive,
                )
            }
        }
        if (summary != null && summary.pendingPaidMinor > 0) {
            item(key = "pending") {
                InfoBanner(
                    "A pending payment of ${MoneyFormatter.format(summary.pendingPaidMinor, summary.currency)} stays pending and still posts normally.",
                    Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/** 21 · Archived expenses: hidden records with their net cost and a Restore action. */
@Composable
fun ArchivedExpensesScreen(nav: NavController) {
    val engine = rememberEngine()
    val submitter = rememberSubmitter()
    var restoreId by rememberSaveable { mutableStateOf<String?>(null) }
    if (engine == null) { Loading(); return }
    val snapshot = engine.snapshot
    val zone = engine.context.zone
    val archived = remember(engine) { snapshot.expenses.filter { it.isArchived }.sortedByDescending { it.archivedAt } }
    val summaries = remember(engine) { archived.associate { it.id to engine.expenseSummary(it.id) } }

    LedgerScaffold(
        title = "Archived expenses",
        context = if (archived.isEmpty()) "Nothing archived" else "${archived.size} hidden · totals still include them",
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
    ) {
        if (archived.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Icons.Outlined.Inventory2,
                    "No archived expenses",
                    "Archive an expense from its details to hide it from browsing. Its posted effects stay in balances and reports.",
                )
            }
        } else {
            item(key = "note") {
                InfoBanner("Archived expenses are hidden from Expenses, Activity and search. Their posted amounts still count in balances, budgets and reports.")
            }
            item(key = "list") {
                RowGroup(Modifier.padding(top = 8.dp)) {
                    archived.forEachIndexed { i, expense ->
                        if (i > 0) GroupDivider()
                        val summary = summaries[expense.id]
                        val merchant = expense.platformId?.let { snapshot.platformById[it]?.name }
                        val archivedOn = expense.archivedAt?.let { "Archived ${LedgerDates.day(LedgerDates.localDate(it, zone))}" }
                        LedgerRow(
                            title = expense.title,
                            subtitle = listOfNotNull(LedgerDates.day(expense.date), merchant, archivedOn).joinToString(" · "),
                            icon = Icons.Outlined.ShoppingBag,
                            amount = summary?.let { MoneyFormatter.format(it.netCostMinor, it.currency) },
                            amountLabel = summary?.let { "Net cost" },
                            onClick = { nav.navigate(ExpenseDetailsRoute(expense.id)) },
                            trailing = { TextButton(onClick = { restoreId = expense.id }) { Text("Restore") } },
                        )
                    }
                }
            }
        }
    }

    val restoring = restoreId?.let { snapshot.expenseById[it] }
    if (restoring != null) {
        ConfirmDialog(
            title = "Restore “${restoring.title}”?",
            body = "It returns to ordinary browsing and search. Its original posting and totals are unchanged.",
            confirmText = "Restore",
            onConfirm = {
                restoreId = null
                submitter.run({ ledger.records { setExpenseArchived(restoring.id, false) } }) { submitter.message("Restored ${restoring.title}") }
            },
            onDismiss = { restoreId = null },
        )
    }
}
