package com.gajjartejas.expenses.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.gajjartejas.expenses.feature.library.RestoreNotice
import kotlin.reflect.KClass

enum class TopLevel(val label: String, val icon: ImageVector, val route: Any, val routeClass: KClass<*>) {
    HOME("Home", Icons.Outlined.Home, HomeRoute, HomeRoute::class),
    EXPENSES("Expenses", Icons.AutoMirrored.Outlined.ReceiptLong, ExpensesRoute, ExpensesRoute::class),
    ANALYTICS("Analytics", Icons.Outlined.Insights, AnalyticsRoute, AnalyticsRoute::class),
    ACCOUNTS("Accounts", Icons.Outlined.AccountBalanceWallet, AccountsRoute, AccountsRoute::class),
    MORE("More", Icons.Outlined.MoreHoriz, MoreRoute, MoreRoute::class),
}

@Composable
fun ExpensesNavigation(nav: NavHostController = rememberNavController()) {
    val entry by nav.currentBackStackEntryAsState()
    val destination = entry?.destination
    val current = TopLevel.entries.firstOrNull { tab -> destination?.hierarchy?.any { it.hasRoute(tab.routeClass) } == true }
    val adaptive = NavigationSuiteScaffoldDefaults.calculateFromAdaptiveInfo(currentWindowAdaptiveInfo())

    NavigationSuiteScaffold(
        layoutType = if (current != null) adaptive else NavigationSuiteType.None,
        navigationSuiteItems = {
            TopLevel.entries.forEach { tab ->
                item(
                    selected = tab == current,
                    onClick = { nav.navigateTopLevel(tab) },
                    icon = { Icon(tab.icon, contentDescription = null) },
                    label = { TabLabel(tab.label) },
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        NavHost(navController = nav, startDestination = HomeRoute) {
            appGraph(nav)
        }
    }
    RestoreNotice()
}

/** Five labels share the bar's width, so their text grows only slightly; at full size they would break mid-word. */
@Composable
private fun TabLabel(text: String) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.15f))) {
        Text(text, maxLines = 1)
    }
}

fun NavController.navigateTopLevel(tab: TopLevel) {
    navigate(tab.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Registers every screen. Implemented in [ScreenRegistry]. */
fun NavGraphBuilder.appGraph(nav: NavController) = registerScreens(nav)
