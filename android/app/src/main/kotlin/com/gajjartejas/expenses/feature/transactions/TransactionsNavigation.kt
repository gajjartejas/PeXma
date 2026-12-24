package com.gajjartejas.expenses.feature.transactions

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.gajjartejas.expenses.navigation.ArchiveExpenseRoute
import com.gajjartejas.expenses.navigation.ArchivedExpensesRoute
import com.gajjartejas.expenses.navigation.CorrectPaymentRoute
import com.gajjartejas.expenses.navigation.EditExpenseRoute
import com.gajjartejas.expenses.navigation.LinkCashbackRoute
import com.gajjartejas.expenses.navigation.RecordCashbackRoute
import com.gajjartejas.expenses.navigation.RecordRefundRoute
import com.gajjartejas.expenses.navigation.RelatedTransactionsRoute
import com.gajjartejas.expenses.navigation.ReverseCashbackRoute
import com.gajjartejas.expenses.navigation.SplitCategoriesRoute
import com.gajjartejas.expenses.navigation.TransactionDetailsRoute

/** Registers screens 17–21 (expense maintenance) and 30–35 (transactions, cashback and refunds). */
fun NavGraphBuilder.registerTransactionScreens(nav: NavController) {
    composable<EditExpenseRoute> { entry -> EditExpenseScreen(nav, entry.toRoute<EditExpenseRoute>().expenseId) }
    composable<SplitCategoriesRoute> { entry -> SplitCategoriesScreen(nav, entry.toRoute<SplitCategoriesRoute>().transactionId) }
    composable<CorrectPaymentRoute> { entry -> CorrectPaymentScreen(nav, entry.toRoute<CorrectPaymentRoute>().transactionId) }
    composable<ArchiveExpenseRoute> { entry -> ArchiveExpenseScreen(nav, entry.toRoute<ArchiveExpenseRoute>().expenseId) }
    composable<ArchivedExpensesRoute> { ArchivedExpensesScreen(nav) }
    composable<TransactionDetailsRoute> { entry -> TransactionDetailsScreen(nav, entry.toRoute<TransactionDetailsRoute>().transactionId) }
    composable<RelatedTransactionsRoute> { entry -> RelatedTransactionsScreen(nav, entry.toRoute<RelatedTransactionsRoute>().transactionId) }
    composable<LinkCashbackRoute> { entry ->
        val args = entry.toRoute<LinkCashbackRoute>()
        LinkCashbackScreen(nav, args.cashbackId, args.purchaseId)
    }
    composable<RecordCashbackRoute> { entry -> RecordCashbackScreen(nav, entry.toRoute<RecordCashbackRoute>().purchaseId) }
    composable<ReverseCashbackRoute> { entry -> ReverseCashbackScreen(nav, entry.toRoute<ReverseCashbackRoute>().cashbackId) }
    composable<RecordRefundRoute> { entry -> RecordRefundScreen(nav, entry.toRoute<RecordRefundRoute>().purchaseId) }
}
