package com.gajjartejas.expenses.navigation

import kotlinx.serialization.Serializable

// Top-level tabs, in the order Home, Expenses, Analytics, Accounts, More.
@Serializable object HomeRoute
@Serializable object ExpensesRoute
@Serializable object AnalyticsRoute
@Serializable object AccountsRoute
@Serializable object MoreRoute

// Overview and discovery (01–09)
@Serializable object DateRangeRoute
@Serializable object SearchRoute
@Serializable object FilterRoute
@Serializable data class CategoryAnalyticsRoute(val categoryId: String? = null)
@Serializable object MethodAnalyticsRoute

// Add-expense flow (10–15) shares one draft scoped to this graph.
@Serializable data class AddExpenseGraph(val recurringId: String? = null)
@Serializable object AddExpenseFormRoute
@Serializable object ExpenseItemsRoute
@Serializable object ChooseItemRoute
@Serializable data class DraftItemRoute(val index: Int)
@Serializable data class EditDraftItemRoute(val index: Int = -1, val catalogItemId: String? = null)
@Serializable object ConfirmExpenseRoute

// Purchases and items (16–21)
@Serializable data class ExpenseDetailsRoute(val expenseId: String)
@Serializable data class EditExpenseRoute(val expenseId: String)
@Serializable data class SplitCategoriesRoute(val transactionId: String)
@Serializable data class CorrectPaymentRoute(val transactionId: String)
@Serializable data class ArchiveExpenseRoute(val expenseId: String)
@Serializable object ArchivedExpensesRoute

// Ledger and accounts (22–39)
@Serializable data class AddSourceRoute(val type: String? = null, val name: String? = null, val currency: String? = null)
@Serializable data class AccountDetailsRoute(val sourceId: String)
@Serializable data class EditSourceRoute(val sourceId: String)
@Serializable object PaymentMethodsRoute
@Serializable data class EditMethodRoute(val methodId: String? = null, val name: String? = null)
@Serializable data class RecordTransactionRoute(val sourceId: String? = null)
@Serializable data class TransactionDetailsRoute(val transactionId: String)
@Serializable data class RelatedTransactionsRoute(val transactionId: String)
@Serializable data class LinkCashbackRoute(val cashbackId: String? = null, val purchaseId: String? = null)
@Serializable data class RecordCashbackRoute(val purchaseId: String? = null)
@Serializable data class ReverseCashbackRoute(val cashbackId: String)
@Serializable data class RecordRefundRoute(val purchaseId: String)
@Serializable data class TransferRoute(val fromId: String? = null)
@Serializable data class PayCardRoute(val cardId: String? = null)
@Serializable data class SnapshotsRoute(val sourceId: String)
@Serializable data class RecordSnapshotRoute(val sourceId: String)

// Budgets and schedules (40–47)
@Serializable object BudgetsRoute
@Serializable data class BudgetDetailsRoute(val budgetId: String)
@Serializable data class EditBudgetRoute(val budgetId: String? = null)
@Serializable object PendingConversionsRoute
@Serializable data class SaveEquivalentRoute(val transactionId: String, val currency: String? = null)
@Serializable object RecurringRoute
@Serializable data class RecurringDetailsRoute(val recurringId: String)
@Serializable data class EditRecurringRoute(val recurringId: String? = null)

// Library and history (48–55)
@Serializable object CategoriesRoute
@Serializable data class EditCategoryRoute(val categoryId: String? = null, val parentId: String? = null, val name: String? = null)
@Serializable object MerchantsRoute
@Serializable data class EditMerchantRoute(val platformId: String? = null, val name: String? = null)
@Serializable data class AttachmentsRoute(val ownerKind: String, val ownerId: String)
@Serializable data class ReceiptPreviewRoute(val attachmentId: String)
@Serializable data class AuditHistoryRoute(val entityType: String? = null, val entityId: String? = null)
@Serializable object ItemCatalogRoute
@Serializable data class CatalogItemRoute(val itemId: String)
@Serializable data class EditCatalogItemRoute(val itemId: String? = null)
@Serializable object SettingsRoute
@Serializable object SyncRoute
@Serializable object ExportRoute

/** The icons to choose from for one record. [icon] is the present choice, as IconChoice writes it. */
@Serializable data class ChooseIconRoute(val key: String, val forWhat: String, val icon: String, val ownPicture: Boolean = true)

/** The choices of one field on a form. See feature/common/ChooseScreen.kt for what [kind] and [accounts] can be. */
@Serializable data class ChooseRoute(
    val kind: String,
    val key: String,
    val title: String,
    val selected: List<String> = emptyList(),
    val none: String? = null,
    val multiple: Boolean = false,
    val currency: String? = null,
    val accounts: String = "ANY",
    val exclude: String? = null,
    val expenseOnly: Boolean = false,
)
