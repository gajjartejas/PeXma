package com.example.expenses.feature.accounts

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.example.expenses.navigation.AccountDetailsRoute
import com.example.expenses.navigation.AccountsRoute
import com.example.expenses.navigation.AddSourceRoute
import com.example.expenses.navigation.EditMethodRoute
import com.example.expenses.navigation.EditSourceRoute
import com.example.expenses.navigation.PayCardRoute
import com.example.expenses.navigation.PaymentMethodsRoute
import com.example.expenses.navigation.RecordSnapshotRoute
import com.example.expenses.navigation.RecordTransactionRoute
import com.example.expenses.navigation.SnapshotsRoute
import com.example.expenses.navigation.TransferRoute

/** Registers screens 22–29 and 36–39: payment sources, methods, standalone events, transfers, repayments and snapshots. */
fun NavGraphBuilder.registerAccountsScreens(nav: NavController) {
    composable<AccountsRoute> { AccountsScreen(nav) }
    composable<AddSourceRoute> { entry -> AddSourceScreen(nav, entry.toRoute<AddSourceRoute>().type) }
    composable<AccountDetailsRoute> { entry -> AccountDetailsScreen(nav, entry.toRoute<AccountDetailsRoute>().sourceId) }
    composable<EditSourceRoute> { entry -> EditSourceScreen(nav, entry.toRoute<EditSourceRoute>().sourceId) }
    composable<PaymentMethodsRoute> { PaymentMethodsScreen(nav) }
    composable<EditMethodRoute> { entry -> EditMethodScreen(nav, entry.toRoute<EditMethodRoute>().methodId) }
    composable<RecordTransactionRoute> { entry -> RecordTransactionScreen(nav, entry.toRoute<RecordTransactionRoute>().sourceId) }
    composable<TransferRoute> { entry -> TransferScreen(nav, entry.toRoute<TransferRoute>().fromId) }
    composable<PayCardRoute> { entry -> PayCardScreen(nav, entry.toRoute<PayCardRoute>().cardId) }
    composable<SnapshotsRoute> { entry -> SnapshotsScreen(nav, entry.toRoute<SnapshotsRoute>().sourceId) }
    composable<RecordSnapshotRoute> { entry -> RecordSnapshotScreen(nav, entry.toRoute<RecordSnapshotRoute>().sourceId) }
}
