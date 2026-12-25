package com.gajjartejas.expenses.feature.accounts

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.toRoute
import com.gajjartejas.expenses.navigation.AccountDetailsRoute
import com.gajjartejas.expenses.navigation.AccountsRoute
import com.gajjartejas.expenses.navigation.AddSourceRoute
import com.gajjartejas.expenses.navigation.EditMethodRoute
import com.gajjartejas.expenses.navigation.EditSourceRoute
import com.gajjartejas.expenses.navigation.PayCardRoute
import com.gajjartejas.expenses.navigation.PaymentMethodsRoute
import com.gajjartejas.expenses.navigation.RecordSnapshotRoute
import com.gajjartejas.expenses.navigation.RecordTransactionRoute
import com.gajjartejas.expenses.navigation.SnapshotsRoute
import com.gajjartejas.expenses.navigation.TopLevel
import com.gajjartejas.expenses.navigation.TransferRoute
import com.gajjartejas.expenses.navigation.screen
import com.gajjartejas.expenses.navigation.tab

/** Registers screens 22–29 and 36–39: payment sources, methods, standalone events, transfers, repayments and snapshots. */
fun NavGraphBuilder.registerAccountsScreens(nav: NavController) {
    tab<AccountsRoute>(nav, TopLevel.ACCOUNTS) { AccountsScreen(nav) }
    screen<AddSourceRoute> { entry -> entry.toRoute<AddSourceRoute>().let { AddSourceScreen(nav, it.type, it.name, it.currency) } }
    screen<AccountDetailsRoute> { entry -> AccountDetailsScreen(nav, entry.toRoute<AccountDetailsRoute>().sourceId) }
    screen<EditSourceRoute> { entry -> EditSourceScreen(nav, entry.toRoute<EditSourceRoute>().sourceId) }
    screen<PaymentMethodsRoute> { PaymentMethodsScreen(nav) }
    screen<EditMethodRoute> { entry -> entry.toRoute<EditMethodRoute>().let { EditMethodScreen(nav, it.methodId, it.name) } }
    screen<RecordTransactionRoute> { entry -> RecordTransactionScreen(nav, entry.toRoute<RecordTransactionRoute>().sourceId) }
    screen<TransferRoute> { entry -> TransferScreen(nav, entry.toRoute<TransferRoute>().fromId) }
    screen<PayCardRoute> { entry -> PayCardScreen(nav, entry.toRoute<PayCardRoute>().cardId) }
    screen<SnapshotsRoute> { entry -> SnapshotsScreen(nav, entry.toRoute<SnapshotsRoute>().sourceId) }
    screen<RecordSnapshotRoute> { entry -> RecordSnapshotScreen(nav, entry.toRoute<RecordSnapshotRoute>().sourceId) }
}
