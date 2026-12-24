package com.example.expenses.feature.insights

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.example.expenses.feature.insights.analytics.AnalyticsScreen
import com.example.expenses.feature.insights.analytics.CategoryAnalyticsScreen
import com.example.expenses.feature.insights.analytics.MethodAnalyticsScreen
import com.example.expenses.feature.insights.budgets.BudgetDetailsScreen
import com.example.expenses.feature.insights.budgets.BudgetsScreen
import com.example.expenses.feature.insights.budgets.EditBudgetScreen
import com.example.expenses.feature.insights.conversions.PendingConversionsScreen
import com.example.expenses.feature.insights.conversions.SaveEquivalentScreen
import com.example.expenses.feature.insights.recurring.EditRecurringScreen
import com.example.expenses.feature.insights.recurring.RecurringDetailsScreen
import com.example.expenses.feature.insights.recurring.RecurringScreen
import com.example.expenses.navigation.AnalyticsRoute
import com.example.expenses.navigation.BudgetDetailsRoute
import com.example.expenses.navigation.BudgetsRoute
import com.example.expenses.navigation.CategoryAnalyticsRoute
import com.example.expenses.navigation.EditBudgetRoute
import com.example.expenses.navigation.EditRecurringRoute
import com.example.expenses.navigation.MethodAnalyticsRoute
import com.example.expenses.navigation.PendingConversionsRoute
import com.example.expenses.navigation.RecurringDetailsRoute
import com.example.expenses.navigation.RecurringRoute
import com.example.expenses.navigation.SaveEquivalentRoute

/** Analytics (07–09), budgets (40–42), conversions (43–44) and recurring expenses (45–47). */
fun NavGraphBuilder.registerInsightsScreens(nav: NavController) {
    composable<AnalyticsRoute> { AnalyticsScreen(nav) }
    composable<CategoryAnalyticsRoute> { entry -> CategoryAnalyticsScreen(nav, entry.toRoute<CategoryAnalyticsRoute>().categoryId) }
    composable<MethodAnalyticsRoute> { MethodAnalyticsScreen(nav) }

    composable<BudgetsRoute> { BudgetsScreen(nav) }
    composable<BudgetDetailsRoute> { entry -> BudgetDetailsScreen(nav, entry.toRoute<BudgetDetailsRoute>().budgetId) }
    composable<EditBudgetRoute> { entry -> EditBudgetScreen(nav, entry.toRoute<EditBudgetRoute>().budgetId) }

    composable<PendingConversionsRoute> { PendingConversionsScreen(nav) }
    composable<SaveEquivalentRoute> { entry ->
        val route = entry.toRoute<SaveEquivalentRoute>()
        SaveEquivalentScreen(nav, route.transactionId, route.currency)
    }

    composable<RecurringRoute> { RecurringScreen(nav) }
    composable<RecurringDetailsRoute> { entry -> RecurringDetailsScreen(nav, entry.toRoute<RecurringDetailsRoute>().recurringId) }
    composable<EditRecurringRoute> { entry -> EditRecurringScreen(nav, entry.toRoute<EditRecurringRoute>().recurringId) }
}
