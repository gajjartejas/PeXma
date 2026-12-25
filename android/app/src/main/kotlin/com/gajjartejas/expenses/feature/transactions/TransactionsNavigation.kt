package com.gajjartejas.expenses.feature.transactions

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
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
import com.gajjartejas.expenses.navigation.screen

/** Registers screens 17–21 (expense maintenance) and 30–35 (transactions, cashback and refunds). */
fun NavGraphBuilder.registerTransactionScreens(nav: NavController) {
    screen<EditExpenseRoute> { entry -> EditExpenseScreen(nav, entry.toRoute<EditExpenseRoute>().expenseId) }
    screen<SplitCategoriesRoute> { entry -> SplitCategoriesScreen(nav, entry.toRoute<SplitCategoriesRoute>().transactionId) }
    screen<CorrectPaymentRoute> { entry -> CorrectPaymentScreen(nav, entry.toRoute<CorrectPaymentRoute>().transactionId) }
    screen<ArchiveExpenseRoute> { entry -> ArchiveExpenseScreen(nav, entry.toRoute<ArchiveExpenseRoute>().expenseId) }
    screen<ArchivedExpensesRoute> { ArchivedExpensesScreen(nav) }
    screen<TransactionDetailsRoute> { entry -> TransactionDetailsScreen(nav, entry.toRoute<TransactionDetailsRoute>().transactionId) }
    screen<RelatedTransactionsRoute> { entry -> RelatedTransactionsScreen(nav, entry.toRoute<RelatedTransactionsRoute>().transactionId) }
    screen<LinkCashbackRoute> { entry ->
        val args = entry.toRoute<LinkCashbackRoute>()
        LinkCashbackScreen(nav, args.cashbackId, args.purchaseId)
    }
    screen<RecordCashbackRoute> { entry -> RecordCashbackScreen(nav, entry.toRoute<RecordCashbackRoute>().purchaseId) }
    screen<ReverseCashbackRoute> { entry -> ReverseCashbackScreen(nav, entry.toRoute<ReverseCashbackRoute>().cashbackId) }
    screen<RecordRefundRoute> { entry -> RecordRefundScreen(nav, entry.toRoute<RecordRefundRoute>().purchaseId) }
}
