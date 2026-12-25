package com.gajjartejas.expenses.feature.library

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.toRoute
import com.gajjartejas.expenses.navigation.AttachmentsRoute
import com.gajjartejas.expenses.navigation.AuditHistoryRoute
import com.gajjartejas.expenses.navigation.CategoriesRoute
import com.gajjartejas.expenses.navigation.EditCategoryRoute
import com.gajjartejas.expenses.navigation.EditMerchantRoute
import com.gajjartejas.expenses.navigation.ExportRoute
import com.gajjartejas.expenses.navigation.MerchantsRoute
import com.gajjartejas.expenses.navigation.MoreRoute
import com.gajjartejas.expenses.navigation.ReceiptPreviewRoute
import com.gajjartejas.expenses.navigation.SettingsRoute
import com.gajjartejas.expenses.navigation.SyncRoute
import com.gajjartejas.expenses.navigation.TopLevel
import com.gajjartejas.expenses.navigation.screen
import com.gajjartejas.expenses.navigation.tab

/** Library and history (48–55) plus Settings. */
fun NavGraphBuilder.registerLibraryScreens(nav: NavController) {
    screen<CategoriesRoute> { CategoriesScreen(nav) }
    screen<EditCategoryRoute> { entry ->
        val args = entry.toRoute<EditCategoryRoute>()
        EditCategoryScreen(nav, args.categoryId, args.parentId, args.name)
    }
    screen<MerchantsRoute> { MerchantsScreen(nav) }
    screen<EditMerchantRoute> { entry ->
        val args = entry.toRoute<EditMerchantRoute>()
        EditMerchantScreen(nav, args.platformId, args.name)
    }
    screen<AttachmentsRoute> { entry ->
        val args = entry.toRoute<AttachmentsRoute>()
        AttachmentsScreen(nav, args.ownerKind, args.ownerId)
    }
    screen<ReceiptPreviewRoute> { entry ->
        val args = entry.toRoute<ReceiptPreviewRoute>()
        ReceiptPreviewScreen(nav, args.attachmentId)
    }
    screen<AuditHistoryRoute> { entry ->
        val args = entry.toRoute<AuditHistoryRoute>()
        AuditHistoryScreen(nav, args.entityType, args.entityId)
    }
    tab<MoreRoute>(nav, TopLevel.MORE) { MoreScreen(nav) }
    screen<SettingsRoute> { SettingsScreen(nav) }
    screen<SyncRoute> { SyncScreen(nav) }
    screen<ExportRoute> { ExportScreen(nav) }
}
