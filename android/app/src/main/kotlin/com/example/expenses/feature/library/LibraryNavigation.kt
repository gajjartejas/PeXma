package com.example.expenses.feature.library

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.example.expenses.navigation.AttachmentsRoute
import com.example.expenses.navigation.AuditHistoryRoute
import com.example.expenses.navigation.CategoriesRoute
import com.example.expenses.navigation.EditCategoryRoute
import com.example.expenses.navigation.EditMerchantRoute
import com.example.expenses.navigation.MerchantsRoute
import com.example.expenses.navigation.MoreRoute
import com.example.expenses.navigation.ReceiptPreviewRoute
import com.example.expenses.navigation.SettingsRoute
import com.example.expenses.navigation.SyncRoute

/** Library and history (48–55) plus Settings. */
fun NavGraphBuilder.registerLibraryScreens(nav: NavController) {
    composable<CategoriesRoute> { CategoriesScreen(nav) }
    composable<EditCategoryRoute> { entry ->
        val args = entry.toRoute<EditCategoryRoute>()
        EditCategoryScreen(nav, args.categoryId, args.parentId)
    }
    composable<MerchantsRoute> { MerchantsScreen(nav) }
    composable<EditMerchantRoute> { entry ->
        val args = entry.toRoute<EditMerchantRoute>()
        EditMerchantScreen(nav, args.platformId)
    }
    composable<AttachmentsRoute> { entry ->
        val args = entry.toRoute<AttachmentsRoute>()
        AttachmentsScreen(nav, args.ownerKind, args.ownerId)
    }
    composable<ReceiptPreviewRoute> { entry ->
        val args = entry.toRoute<ReceiptPreviewRoute>()
        ReceiptPreviewScreen(nav, args.attachmentId)
    }
    composable<AuditHistoryRoute> { entry ->
        val args = entry.toRoute<AuditHistoryRoute>()
        AuditHistoryScreen(nav, args.entityType, args.entityId)
    }
    composable<MoreRoute> { MoreScreen(nav) }
    composable<SettingsRoute> { SettingsScreen(nav) }
    composable<SyncRoute> { SyncScreen(nav) }
}
