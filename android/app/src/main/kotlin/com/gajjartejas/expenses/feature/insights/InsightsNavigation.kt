package com.gajjartejas.expenses.feature.insights

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.gajjartejas.expenses.feature.insights.analytics.AnalyticsScreen
import com.gajjartejas.expenses.feature.insights.analytics.CategoryAnalyticsScreen
import com.gajjartejas.expenses.feature.insights.analytics.MethodAnalyticsScreen
import com.gajjartejas.expenses.feature.insights.budgets.BudgetDetailsScreen
import com.gajjartejas.expenses.feature.insights.budgets.BudgetsScreen
import com.gajjartejas.expenses.feature.insights.budgets.EditBudgetScreen
import com.gajjartejas.expenses.feature.insights.conversions.PendingConversionsScreen
import com.gajjartejas.expenses.feature.insights.conversions.SaveEquivalentScreen
import com.gajjartejas.expenses.feature.insights.recurring.EditRecurringScreen
import com.gajjartejas.expenses.feature.insights.recurring.RecurringDetailsScreen
import com.gajjartejas.expenses.feature.insights.recurring.RecurringScreen
import com.gajjartejas.expenses.navigation.AnalyticsRoute
import com.gajjartejas.expenses.navigation.BudgetDetailsRoute
import com.gajjartejas.expenses.navigation.BudgetsRoute
import com.gajjartejas.expenses.navigation.CategoryAnalyticsRoute
import com.gajjartejas.expenses.navigation.EditBudgetRoute
import com.gajjartejas.expenses.navigation.EditRecurringRoute
import com.gajjartejas.expenses.navigation.MethodAnalyticsRoute
import com.gajjartejas.expenses.navigation.PendingConversionsRoute
import com.gajjartejas.expenses.navigation.RecurringDetailsRoute
import com.gajjartejas.expenses.navigation.RecurringRoute
import com.gajjartejas.expenses.navigation.SaveEquivalentRoute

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
