package com.gajjartejas.expenses.feature.library

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.gajjartejas.expenses.navigation.AttachmentsRoute
import com.gajjartejas.expenses.navigation.AuditHistoryRoute
import com.gajjartejas.expenses.navigation.CategoriesRoute
import com.gajjartejas.expenses.navigation.EditCategoryRoute
import com.gajjartejas.expenses.navigation.EditMerchantRoute
import com.gajjartejas.expenses.navigation.MerchantsRoute
import com.gajjartejas.expenses.navigation.MoreRoute
import com.gajjartejas.expenses.navigation.ReceiptPreviewRoute
import com.gajjartejas.expenses.navigation.SettingsRoute
import com.gajjartejas.expenses.navigation.ExportRoute
import com.gajjartejas.expenses.navigation.SyncRoute

/** Library and history (48–55) plus Settings. */
fun NavGraphBuilder.registerLibraryScreens(nav: NavController) {
    composable<CategoriesRoute> { CategoriesScreen(nav) }
    composable<EditCategoryRoute> { entry ->
        val args = entry.toRoute<EditCategoryRoute>()
        EditCategoryScreen(nav, args.categoryId, args.parentId, args.name)
    }
    composable<MerchantsRoute> { MerchantsScreen(nav) }
    composable<EditMerchantRoute> { entry ->
        val args = entry.toRoute<EditMerchantRoute>()
        EditMerchantScreen(nav, args.platformId, args.name)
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
    composable<ExportRoute> { ExportScreen(nav) }
}
