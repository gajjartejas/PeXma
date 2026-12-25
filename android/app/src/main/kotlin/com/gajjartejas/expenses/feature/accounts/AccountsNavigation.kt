package com.gajjartejas.expenses.feature.accounts

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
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
import com.gajjartejas.expenses.navigation.TransferRoute

/** Registers screens 22–29 and 36–39: payment sources, methods, standalone events, transfers, repayments and snapshots. */
fun NavGraphBuilder.registerAccountsScreens(nav: NavController) {
    composable<AccountsRoute> { AccountsScreen(nav) }
    composable<AddSourceRoute> { entry -> entry.toRoute<AddSourceRoute>().let { AddSourceScreen(nav, it.type, it.name, it.currency) } }
    composable<AccountDetailsRoute> { entry -> AccountDetailsScreen(nav, entry.toRoute<AccountDetailsRoute>().sourceId) }
    composable<EditSourceRoute> { entry -> EditSourceScreen(nav, entry.toRoute<EditSourceRoute>().sourceId) }
    composable<PaymentMethodsRoute> { PaymentMethodsScreen(nav) }
    composable<EditMethodRoute> { entry -> entry.toRoute<EditMethodRoute>().let { EditMethodScreen(nav, it.methodId, it.name) } }
    composable<RecordTransactionRoute> { entry -> RecordTransactionScreen(nav, entry.toRoute<RecordTransactionRoute>().sourceId) }
    composable<TransferRoute> { entry -> TransferScreen(nav, entry.toRoute<TransferRoute>().fromId) }
    composable<PayCardRoute> { entry -> PayCardScreen(nav, entry.toRoute<PayCardRoute>().cardId) }
    composable<SnapshotsRoute> { entry -> SnapshotsScreen(nav, entry.toRoute<SnapshotsRoute>().sourceId) }
    composable<RecordSnapshotRoute> { entry -> RecordSnapshotScreen(nav, entry.toRoute<RecordSnapshotRoute>().sourceId) }
}
