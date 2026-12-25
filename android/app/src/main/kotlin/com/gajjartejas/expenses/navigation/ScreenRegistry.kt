package com.gajjartejas.expenses.navigation

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import com.gajjartejas.expenses.feature.accounts.registerAccountsScreens
import com.gajjartejas.expenses.feature.common.ChooseIconScreen
import com.gajjartejas.expenses.feature.common.ChooseScreen
import com.gajjartejas.expenses.feature.expenses.ExpensesScreen
import com.gajjartejas.expenses.feature.expenses.FilterScreen
import com.gajjartejas.expenses.feature.expenses.SearchScreen
import com.gajjartejas.expenses.feature.home.DateRangeScreen
import com.gajjartejas.expenses.feature.home.HomeScreen
import com.gajjartejas.expenses.feature.insights.registerInsightsScreens
import com.gajjartejas.expenses.feature.library.registerLibraryScreens
import com.gajjartejas.expenses.feature.purchase.registerPurchaseScreens
import com.gajjartejas.expenses.feature.transactions.registerTransactionScreens

internal fun NavGraphBuilder.registerScreens(nav: NavController) {
    tab<HomeRoute>(nav, TopLevel.HOME) { HomeScreen(nav) }
    tab<ExpensesRoute>(nav, TopLevel.EXPENSES) { ExpensesScreen(nav) }
    screen<DateRangeRoute> { DateRangeScreen(nav) }
    screen<SearchRoute> { SearchScreen(nav) }
    screen<FilterRoute> { FilterScreen(nav) }
    screen<ChooseRoute> { ChooseScreen(nav, it) }
    screen<ChooseIconRoute> { ChooseIconScreen(nav, it) }
    registerPurchaseScreens(nav)
    registerAccountsScreens(nav)
    registerInsightsScreens(nav)
    registerTransactionScreens(nav)
    registerLibraryScreens(nav)
}
