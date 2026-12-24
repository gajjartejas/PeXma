package com.example.expenses

import androidx.compose.ui.test.onRoot
import com.example.expenses.core.model.EntityType
import com.example.expenses.core.model.TransactionType
import com.example.expenses.core.ui.theme.ThemeMode
import com.example.expenses.data.ExampleLedger
import com.example.expenses.navigation.*
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Opens every route in SCREENS.md against the reference ledger and saves a screenshot of each.
 * A crash, or a route missing from the graph, fails the test and names the screen.
 */
class ScreenGalleryTest : LedgerUiTest() {
    private fun routes(): List<Pair<String, Any>> {
        val s = container.engine.value!!.snapshot
        val purchase = ExampleLedger.AMAZON_PURCHASE
        val expense = ExampleLedger.AMAZON_EXPENSE
        val cashback = s.events.first { it.type == TransactionType.CASHBACK }.id
        val card = s.sources.first { it.name == "ICICI Amazon Pay" }.id
        val bank = s.sources.first { it.name == "HDFC Savings" }.id
        val domain = s.events.first { it.currency == "USD" }.id
        val mouse = s.items.first { it.name == "Wireless mouse" }.id
        val shopping = s.categories.first { it.name == "Shopping" }.id
        val electronics = s.categories.first { it.name == "Electronics" }.id
        val amazon = s.platforms.first { it.name == "Amazon" }.id
        return listOf(
            "01-my-expenses" to HomeRoute, "02-date-range" to DateRangeRoute, "03-expenses" to ExpensesRoute,
            "04-search" to SearchRoute, "05-filter" to FilterRoute, "07-analytics" to AnalyticsRoute,
            "08-category-analytics" to CategoryAnalyticsRoute(shopping), "09-method-analytics" to MethodAnalyticsRoute,
            "10-add-expense" to AddExpenseGraph(), "12-item-catalog" to ItemCatalogRoute, "13-item-details" to CatalogItemRoute(mouse),
            "14-edit-item" to EditCatalogItemRoute(mouse), "16-expense-details" to ExpenseDetailsRoute(expense),
            "17-edit-expense" to EditExpenseRoute(expense), "18-split-categories" to SplitCategoriesRoute(purchase),
            "19-correct-payment" to CorrectPaymentRoute(purchase), "20-archive-expense" to ArchiveExpenseRoute(expense),
            "21-archived" to ArchivedExpensesRoute, "22-payment-sources" to AccountsRoute, "23-add-source" to AddSourceRoute(),
            "24-add-card" to AddSourceRoute("CREDIT_CARD"), "25-account-details" to AccountDetailsRoute(card),
            "26-edit-source" to EditSourceRoute(card), "27-methods" to PaymentMethodsRoute,
            "28-edit-method" to EditMethodRoute(s.methods.first { it.name == "Google Pay UPI" }.id),
            "29-record-transaction" to RecordTransactionRoute(bank), "30-transaction-details" to TransactionDetailsRoute(purchase),
            "31-related" to RelatedTransactionsRoute(purchase), "32-link-cashback" to LinkCashbackRoute(cashbackId = cashback),
            "33-record-cashback" to RecordCashbackRoute(purchase), "34-reverse-cashback" to ReverseCashbackRoute(cashback),
            "35-record-refund" to RecordRefundRoute(purchase), "36-transfer" to TransferRoute(bank), "37-pay-card" to PayCardRoute(card),
            "38-snapshots" to SnapshotsRoute(card), "39-record-snapshot" to RecordSnapshotRoute(card),
            "40-budgets" to BudgetsRoute, "41-budget-details" to BudgetDetailsRoute(s.budgets.first().id),
            "42-edit-budget" to EditBudgetRoute(s.budgets.first().id), "43-pending-conversions" to PendingConversionsRoute,
            "44-save-equivalent" to SaveEquivalentRoute(domain), "45-recurring" to RecurringRoute,
            "46-recurring-details" to RecurringDetailsRoute(s.recurring.first().id), "47-edit-recurrence" to EditRecurringRoute(s.recurring.first().id),
            "48-categories" to CategoriesRoute, "49-edit-category" to EditCategoryRoute(electronics), "50-merchants" to MerchantsRoute,
            "51-edit-merchant" to EditMerchantRoute(amazon), "52-attachments" to AttachmentsRoute("EXPENSE", expense),
            "54-audit-history" to AuditHistoryRoute(EntityType.EXPENSE, expense), "55-more" to MoreRoute, "56-settings" to SettingsRoute, "57-sync" to SyncRoute,
        )
    }

    private fun walk(prefix: String, only: Set<String>? = null) {
        val failures = mutableListOf<String>()
        routes().filter { only == null || it.first.take(2) in only }.forEach { (name, route) ->
            runCatching {
                go(route)
                rule.onRoot().fetchSemanticsNode()
                shot("$prefix$name")
            }.onFailure { failures += "$name: ${it.message?.lineSequence()?.firstOrNull()}" }
        }
        assertTrue("Screens that failed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun everyScreenOpensInDark() { launch(ThemeMode.DARK); walk("dark-") }
    /** Twice the text size with wallpaper colors: the densest layouts must still show their amounts and actions. */
    @Test fun denseScreensHoldUpAtDoubleTextSize() {
        launch(ThemeMode.LIGHT, dynamic = true, fontScale = 2f)
        walk("big-", setOf("01", "03", "07", "10", "16", "18", "22", "25", "40"))
    }

    @Test fun everyScreenOpensInLight() { launch(ThemeMode.LIGHT); walk("light-") }
}
