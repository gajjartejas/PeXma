package com.gajjartejas.expenses.feature.purchase

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.compose.navigation
import androidx.navigation.toRoute
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.navigation.AddExpenseFormRoute
import com.gajjartejas.expenses.navigation.AddExpenseGraph
import com.gajjartejas.expenses.navigation.CatalogItemRoute
import com.gajjartejas.expenses.navigation.ChooseItemRoute
import com.gajjartejas.expenses.navigation.ConfirmExpenseRoute
import com.gajjartejas.expenses.navigation.DraftItemRoute
import com.gajjartejas.expenses.navigation.EditCatalogItemRoute
import com.gajjartejas.expenses.navigation.EditDraftItemRoute
import com.gajjartejas.expenses.navigation.ExpenseDetailsRoute
import com.gajjartejas.expenses.navigation.ExpenseItemsRoute
import com.gajjartejas.expenses.navigation.ItemCatalogRoute

/** The draft ViewModel lives on the AddExpenseGraph entry, so all six steps share one unsaved purchase. */
@Composable
private fun NavBackStackEntry.draftViewModel(nav: NavController): AddExpenseViewModel {
    val container = LocalAppContainer.current
    val parent = remember(this) { nav.getBackStackEntry<AddExpenseGraph>() }
    val recurringId = remember(parent) { parent.toRoute<AddExpenseGraph>().recurringId }
    return viewModel(
        viewModelStoreOwner = parent,
        factory = viewModelFactory { initializer { AddExpenseViewModel(container, createSavedStateHandle(), recurringId) } },
    )
}

fun NavGraphBuilder.registerPurchaseScreens(nav: NavController) {
    navigation<AddExpenseGraph>(startDestination = AddExpenseFormRoute) {
        composable<AddExpenseFormRoute> { AddExpenseFormScreen(nav, it.draftViewModel(nav)) }
        composable<ExpenseItemsRoute> { ExpenseItemsScreen(nav, it.draftViewModel(nav)) }
        composable<ChooseItemRoute> { entry ->
            val vm = entry.draftViewModel(nav)
            ChooseItemScreen(
                nav = nav, vm = vm,
                onSelect = { itemId ->
                    val existing = vm.state.value.lines.indexOfFirst { it.itemId == itemId }
                    nav.navigate(EditDraftItemRoute(index = existing, catalogItemId = itemId.takeIf { existing < 0 }))
                },
                onCreate = { nav.navigate(EditDraftItemRoute(index = -1)) },
            )
        }
        composable<DraftItemRoute> { entry -> DraftItemScreen(nav, entry.draftViewModel(nav), entry.toRoute<DraftItemRoute>().index) }
        composable<EditDraftItemRoute> { entry ->
            val route = entry.toRoute<EditDraftItemRoute>()
            EditDraftItemScreen(nav, entry.draftViewModel(nav), route.index, route.catalogItemId)
        }
        composable<ConfirmExpenseRoute> { ConfirmExpenseScreen(nav, it.draftViewModel(nav)) }
    }
    composable<ExpenseDetailsRoute> { ExpenseDetailsScreen(nav, it.toRoute<ExpenseDetailsRoute>().expenseId) }
    composable<ItemCatalogRoute> { ItemCatalogScreen(nav) }
    composable<CatalogItemRoute> { CatalogItemScreen(nav, it.toRoute<CatalogItemRoute>().itemId) }
    composable<EditCatalogItemRoute> { EditCatalogItemScreen(nav, it.toRoute<EditCatalogItemRoute>().itemId) }
}
