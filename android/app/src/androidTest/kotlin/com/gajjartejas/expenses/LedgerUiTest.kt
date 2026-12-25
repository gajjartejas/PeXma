package com.gajjartejas.expenses

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.DialogNavigator
import androidx.test.platform.app.InstrumentationRegistry
import com.gajjartejas.expenses.core.model.EntityType
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.core.ui.components.VALUE_FIELD_TAG
import com.gajjartejas.expenses.core.ui.theme.ExpensesTheme
import com.gajjartejas.expenses.core.ui.theme.ThemeMode
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.navigation.*
import com.gajjartejas.expenses.reporting.ActivityFilter
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule

val LedgerSnapshot.balances: Map<String, Long> get() = sources.associate { it.id to balanceOf(it.id) }

/** Runs the real navigation graph against the real on-device SQLite ledger, seeded with the reference data. */
abstract class LedgerUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    protected val container: AppContainer
        get() = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ExpensesApp).container
    protected lateinit var nav: NavHostController
    protected val october = DateRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31))

    protected fun launch(theme: ThemeMode = ThemeMode.DARK, dynamic: Boolean = false, fontScale: Float = 1f) {
        runBlocking { ExampleLedger.load(container.ledger).getOrThrow() }
        container.reporting.setRange(october)
        container.reporting.setFilter(ActivityFilter())
        rule.setContent {
            nav = NavHostController(rule.activity).apply {
                navigatorProvider.addNavigator(ComposeNavigator())
                navigatorProvider.addNavigator(DialogNavigator())
            }.let { created -> androidx.compose.runtime.remember { created } }
            val density = LocalDensity.current
            CompositionLocalProvider(LocalAppContainer provides container, LocalDensity provides Density(density.density, fontScale)) {
                ExpensesTheme(theme, dynamic) { ExpensesNavigation(nav) }
            }
        }
        rule.waitUntil(10_000) { container.engine.value?.snapshot?.sources?.isNotEmpty() == true }
        rule.waitForIdle()
    }

    /** Navigates and confirms the destination really changed to [route]. */
    protected fun go(route: Any) {
        rule.runOnUiThread { nav.navigate(route) }
        rule.waitUntil(8_000) { nav.currentDestination?.hierarchy?.any { it.hasRoute(route::class) } == true }
        rule.waitForIdle()
    }

    protected fun waitText(text: String, substring: Boolean = true) =
        rule.waitUntil(8_000) { rule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }

    protected fun scrollTo(matcher: SemanticsMatcher) {
        if (rule.onAllNodes(matcher).fetchSemanticsNodes().isEmpty()) {
            rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(matcher)
        }
        reveal(matcher)
    }

    /**
     * Scrolls the page until the node is fully inside it. performScrollTo moves only the nearest scroller, which for
     * a chip is its own sideways row, so a tap could land on the bottom bar instead.
     */
    private fun reveal(matcher: SemanticsMatcher, index: Int = 0) {
        repeat(6) {
            val node = rule.onAllNodes(matcher).fetchSemanticsNodes().getOrNull(index) ?: return
            val page = generateSequence(node.parent) { it.parent }
                .firstOrNull { SemanticsProperties.VerticalScrollAxisRange in it.config } ?: return
            val top = node.positionInRoot.y
            val bottom = top + node.size.height
            val view = page.boundsInRoot
            val distance = when {
                top < view.top -> top - view.top - 24f
                bottom > view.bottom -> bottom - view.bottom + 24f
                else -> return
            }
            rule.runOnUiThread { page.config[SemanticsActions.ScrollBy].action!!(0f, distance) }
            rule.waitForIdle()
        }
    }

    protected fun assertShown(text: String) { scrollTo(hasText(text, substring = true)); waitText(text) }

    protected fun click(text: String, substring: Boolean = false) {
        val matcher = hasText(text, substring = substring) and hasClickAction()
        scrollTo(matcher)
        tap(matcher)
    }

    protected fun fill(label: String, value: String) {
        val matcher = hasText(label) and hasSetTextAction()
        scrollTo(matcher)
        rule.onAllNodes(matcher).onFirst().performTextReplacement(value)
        rule.waitForIdle()
    }

    protected val engine get() = container.engine.value!!
    protected val snapshot get() = engine.snapshot

    /** Fills the [index]th field with this label, for forms that repeat a row. */
    protected fun fillNth(label: String, index: Int, value: String) {
        reveal(hasText(label) and hasSetTextAction(), index)
        val node = rule.onAllNodes(hasText(label) and hasSetTextAction())[index]
        node.performTextReplacement(value)
        rule.waitForIdle()
    }

    /** Taps a row or button containing [text], never a text field that happens to hold the same words. */
    protected fun choose(text: String) {
        val matcher = hasText(text, substring = true) and hasClickAction() and !isField
        rule.waitUntil(8_000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        tap(matcher)
    }

    /**
     * Taps a node once it has stopped moving. The keyboard and menus slide in after the app reports itself idle, and a
     * tap aimed at where a button was a moment ago lands on something else.
     */
    protected fun tap(matcher: SemanticsMatcher, index: Int = 0) {
        val typing = rule.onAllNodes(isField and isFocused()).fetchSemanticsNodes().isNotEmpty()
        val needed = if (typing) 6 else 2
        var last: Any? = null
        var still = 0
        repeat(80) {
            rule.waitForIdle()
            reveal(matcher, index)
            val place = rule.onAllNodes(matcher).fetchSemanticsNodes().getOrNull(index)?.run { positionInRoot to size }
            still = if (place != null && place == last) still + 1 else 0
            last = place
            if (still >= needed) {
                rule.onAllNodes(matcher)[index].performClick()
                rule.waitForIdle()
                return
            }
            SystemClock.sleep(50)
        }
        throw AssertionError("Never found a steady place to tap: ${matcher.description}")
    }

    private val choosing get() = nav.currentDestination?.hasRoute(ChooseRoute::class) == true
    private val searchField = SemanticsMatcher("search field") { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith("Search ") } == true } and hasSetTextAction()

    /** Opens the screen with the choices of a field and types in its search. */
    protected fun search(label: String, words: String, index: Int = 0) {
        tap(hasText(label) and hasClickAction() and isField, index)
        await("the choices of $label") { choosing }
        rule.waitUntil(8_000) { rule.onAllNodes(searchField).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodes(searchField).onFirst().performTextReplacement(words)
        rule.waitForIdle()
    }

    /** Adds a record from the choices of a field, which starts with the name that was searched for. */
    protected fun addChoice(label: String, name: String, saveButton: String, fillIn: () -> Unit = {}) {
        val form = nav.currentBackStackEntry!!.id
        search(label, name)
        choose("Add “$name”")
        await("the form for $name") { !choosing }
        rule.waitUntil(8_000) { fieldHolds(name) }
        fillIn()
        click(saveButton)
        await("the form with $label") { nav.currentBackStackEntry?.id == form }
        rule.waitForIdle()
    }

    /** Opens a dropdown, or the screen with a field's choices, by its label and chooses an option containing [option]. */
    protected fun pick(label: String, option: String, index: Int = 0) {
        val form = nav.currentBackStackEntry!!.id
        tap(hasText(label) and hasClickAction() and isField, index)
        rule.waitUntil(8_000) { choosing || rule.onAllNodes(isPopup() or isDialog()).fetchSemanticsNodes().isNotEmpty() }
        if (choosing) {
            rule.waitUntil(8_000) { rule.onAllNodes(searchField).fetchSemanticsNodes().isNotEmpty() }
            rule.onAllNodes(searchField).onFirst().performTextReplacement(option)
            // The list names a category by itself, with its parents below.
            choose(option.substringAfterLast(" › "))
            await("the form with $label") { nav.currentBackStackEntry?.id == form }
            rule.waitForIdle()
            return
        }
        val item = hasText(option, substring = true) and hasClickAction() and !isField and (hasAnyAncestor(isPopup()) or hasAnyAncestor(isDialog()))
        val search = hasText("Search") and hasSetTextAction()
        fun shown(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        rule.waitUntil(8_000) { shown(item) || shown(search) }
        if (shown(search)) rule.onAllNodes(search).onFirst().performTextReplacement(option)
        rule.waitUntil(8_000) { shown(item) }
        rule.onAllNodes(item).onFirst().performScrollTo()
        tap(item)
    }

    /** Chooses a day of the month already showing in the Material date picker. */
    protected fun pickDay(label: String, date: LocalDate) {
        tap(hasText(label) and isField)
        val day = hasText(DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH).format(date), substring = true) and hasClickAction()
        rule.waitUntil(8_000) { rule.onAllNodes(day).fetchSemanticsNodes().isNotEmpty() }
        tap(day)
        tap(hasText("OK") and hasClickAction())
    }

    /** Presses the form's save button and waits for it to close, which only happens after the write commits. */
    protected fun save(button: String, substring: Boolean = false) {
        val form = nav.currentBackStackEntry!!.id
        click(button, substring)
        rule.waitUntil(8_000) { nav.currentBackStackEntry?.id != form }
        rule.waitForIdle()
    }

    /** Presses save on a form that must refuse, and checks that it stays open. */
    protected fun saveRefused(button: String) {
        val form = nav.currentBackStackEntry!!.id
        click(button)
        SystemClock.sleep(500)
        rule.waitForIdle()
        assertEquals("The form should have stayed open", form, nav.currentBackStackEntry!!.id)
    }

    /**
     * Checks that a button can really be pressed while typing. Compose test taps go straight to the app and would
     * succeed even on a button the keyboard covers, so this compares positions on the physical screen.
     */
    protected fun assertAboveKeyboard(button: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        fun keyboardTop() = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?.let { w -> Rect().also(w::getBoundsInScreen).takeIf { it.height() > 200 }?.top }
        rule.waitUntil("keyboard to open", 8_000) { keyboardTop() != null }
        SystemClock.sleep(400) // let the layout settle above the keyboard
        val node = rule.onAllNodes(hasText(button) and hasClickAction() and !isField).fetchSemanticsNodes().firstOrNull()
            ?: throw AssertionError("“$button” is not on screen")
        assertTrue("“$button” is squeezed to ${node.size.height}px high", node.size.height >= 48 * container.appContext.resources.displayMetrics.density.toInt())
        val bottom = node.positionOnScreen.y + node.size.height
        val top = keyboardTop()!!
        assertTrue("“$button” ends at $bottom, behind the keyboard that starts at $top", bottom <= top)
    }

    /** Waits for the published snapshot to satisfy [condition]. */
    protected fun await(what: String, condition: () -> Boolean) = rule.waitUntil(what, 8_000) { condition() }

    /** True once some field holds exactly [text]. */
    protected fun fieldHolds(text: String): Boolean = rule.onAllNodes(
        SemanticsMatcher("field holds $text") { it.config.getOrNull(SemanticsProperties.EditableText)?.text == text } or (hasTestTag(VALUE_FIELD_TAG) and hasText(text)),
    ).fetchSemanticsNodes().isNotEmpty()

    /** A text field, or a field that shows a chosen value and opens a menu or date picker. */
    private val isField = SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText) or hasTestTag(VALUE_FIELD_TAG)

    /** Saves a half-size device screenshot to the app's external files, for checking against SCREENS.md. */
    protected fun shot(name: String) {
        rule.waitForIdle()
        SystemClock.sleep(200) // let the display show the frame Compose has just finished
        val dir = File(container.appContext.getExternalFilesDir(null), "shots").apply { mkdirs() }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val half = Bitmap.createScaledBitmap(bitmap.copy(Bitmap.Config.ARGB_8888, false), bitmap.width / 2, bitmap.height / 2, true)
        File(dir, "$name.jpg").outputStream().use { half.compress(Bitmap.CompressFormat.JPEG, 88, it) }
    }

    /** Every route in SCREENS.md, plus Settings and Sync, opened on the example ledger. */
    protected fun routes(): List<Pair<String, Any>> {
        val s = container.engine.value!!.snapshot
        val purchase = ExampleLedger.AMAZON_PURCHASE
        val expense = ExampleLedger.AMAZON_EXPENSE
        val cashback = s.events.first { it.type == TransactionType.CASHBACK }.id
        val card = s.sources.first { it.name == "ICICI Amazon Pay" }.id
        val bank = s.sources.first { it.name == "HDFC Savings" }.id
        val domain = s.events.first { it.currency == "USD" }.id
        val mouse = s.items.first { it.name == "Wireless mouse" }.id
        val shopping = s.categories.first { it.name == "Shopping" }.id
        val electronics = s.categories.first { it.name == "Electronics" }.id
        val amazon = s.platforms.first { it.name == "Amazon" }.id
        return listOf(
            "01-my-expenses" to HomeRoute, "02-date-range" to DateRangeRoute, "03-expenses" to ExpensesRoute,
            "04-search" to SearchRoute, "05-filter" to FilterRoute, "07-analytics" to AnalyticsRoute,
            "08-category-analytics" to CategoryAnalyticsRoute(shopping), "09-method-analytics" to MethodAnalyticsRoute,
            "10-add-expense" to AddExpenseGraph(), "12-item-catalog" to ItemCatalogRoute, "13-item-details" to CatalogItemRoute(mouse),
            "14-edit-item" to EditCatalogItemRoute(mouse), "16-expense-details" to ExpenseDetailsRoute(expense),
            "17-edit-expense" to EditExpenseRoute(expense), "18-split-categories" to SplitCategoriesRoute(purchase),
            "19-correct-payment" to CorrectPaymentRoute(purchase), "20-archive-expense" to ArchiveExpenseRoute(expense),
            "21-archived" to ArchivedExpensesRoute, "22-payment-sources" to AccountsRoute, "23-add-source" to AddSourceRoute(),
            "24-add-card" to AddSourceRoute("CREDIT_CARD"), "25-account-details" to AccountDetailsRoute(card),
            "26-edit-source" to EditSourceRoute(card), "27-methods" to PaymentMethodsRoute,
            "28-edit-method" to EditMethodRoute(s.methods.first { it.name == "Google Pay UPI" }.id),
            "29-record-transaction" to RecordTransactionRoute(bank), "30-transaction-details" to TransactionDetailsRoute(purchase),
            "31-related" to RelatedTransactionsRoute(purchase), "32-link-cashback" to LinkCashbackRoute(cashbackId = cashback),
            "33-record-cashback" to RecordCashbackRoute(purchase), "34-reverse-cashback" to ReverseCashbackRoute(cashback),
            "35-record-refund" to RecordRefundRoute(purchase), "36-transfer" to TransferRoute(bank), "37-pay-card" to PayCardRoute(card),
            "38-snapshots" to SnapshotsRoute(card), "39-record-snapshot" to RecordSnapshotRoute(card),
            "40-budgets" to BudgetsRoute, "41-budget-details" to BudgetDetailsRoute(s.budgets.first().id),
            "42-edit-budget" to EditBudgetRoute(s.budgets.first().id), "43-pending-conversions" to PendingConversionsRoute,
            "44-save-equivalent" to SaveEquivalentRoute(domain), "45-recurring" to RecurringRoute,
            "46-recurring-details" to RecurringDetailsRoute(s.recurring.first().id), "47-edit-recurrence" to EditRecurringRoute(s.recurring.first().id),
            "48-categories" to CategoriesRoute, "49-edit-category" to EditCategoryRoute(electronics), "50-merchants" to MerchantsRoute,
            "51-edit-merchant" to EditMerchantRoute(amazon), "52-attachments" to AttachmentsRoute("EXPENSE", expense),
            "54-audit-history" to AuditHistoryRoute(EntityType.EXPENSE, expense), "55-more" to MoreRoute, "56-settings" to SettingsRoute, "57-sync" to SyncRoute, "58-export" to ExportRoute,
            "59-choose-merchant" to ChooseRoute("MERCHANT", "x", "Choose merchant", listOf(amazon), none = "No merchant"),
            "60-choose-account" to ChooseRoute("ACCOUNT", "x", "Choose the receiving account", listOf(bank), currency = "INR"),
            "61-choose-category" to ChooseRoute("CATEGORY", "x", "Choose spending category", listOf(electronics), none = "Uncategorized"),
            "62-choose-categories" to ChooseRoute("CATEGORY", "x", "Choose categories", listOf(shopping, electronics), multiple = true, expenseOnly = true),
            "64-choose-icon" to ChooseIconRoute("x", "Amazon", "{\"name\":\"storefront\"}"),
            "63-choose-method" to ChooseRoute("METHOD", "x", "Choose payment method"),
        )
    }
}
