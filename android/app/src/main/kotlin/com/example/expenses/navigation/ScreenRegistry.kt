package com.example.expenses.navigation

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.example.expenses.feature.accounts.registerAccountsScreens
import com.example.expenses.feature.expenses.ExpensesScreen
import com.example.expenses.feature.expenses.FilterScreen
import com.example.expenses.feature.expenses.SearchScreen
import com.example.expenses.feature.home.DateRangeScreen
import com.example.expenses.feature.home.HomeScreen
import com.example.expenses.feature.insights.registerInsightsScreens
import com.example.expenses.feature.library.registerLibraryScreens
import com.example.expenses.feature.purchase.registerPurchaseScreens
import com.example.expenses.feature.transactions.registerTransactionScreens

internal fun NavGraphBuilder.registerScreens(nav: NavController) {
    composable<HomeRoute> { HomeScreen(nav) }
    composable<ExpensesRoute> { ExpensesScreen(nav) }
    composable<DateRangeRoute> { DateRangeScreen(nav) }
    composable<SearchRoute> { SearchScreen(nav) }
    composable<FilterRoute> { FilterScreen(nav) }
    registerPurchaseScreens(nav)
    registerAccountsScreens(nav)
    registerInsightsScreens(nav)
    registerTransactionScreens(nav)
    registerLibraryScreens(nav)
}
