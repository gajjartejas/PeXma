package com.example.expenses

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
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
import com.example.expenses.core.time.DateRange
import com.example.expenses.core.ui.theme.ExpensesTheme
import com.example.expenses.core.ui.theme.ThemeMode
import com.example.expenses.data.ExampleLedger
import com.example.expenses.navigation.ExpensesNavigation
import com.example.expenses.reporting.ActivityFilter
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import java.io.File
import java.time.LocalDate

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
        } else runCatching { rule.onAllNodes(matcher).onFirst().performScrollTo() }
    }

    protected fun assertShown(text: String) { scrollTo(hasText(text, substring = true)); waitText(text) }

    protected fun click(text: String, substring: Boolean = false) {
        val matcher = hasText(text, substring = substring) and hasClickAction()
        scrollTo(matcher)
        rule.onAllNodes(matcher).onFirst().performClick()
        rule.waitForIdle()
    }

    protected fun fill(label: String, value: String) {
        val matcher = hasText(label) and hasSetTextAction()
        scrollTo(matcher)
        rule.onAllNodes(matcher).onFirst().performTextReplacement(value)
        rule.waitForIdle()
    }

    /** Saves a half-size device screenshot to the app's external files, for checking against SCREENS.md. */
    protected fun shot(name: String) {
        rule.waitForIdle()
        SystemClock.sleep(200) // let the display show the frame Compose has just finished
        val dir = File(container.appContext.getExternalFilesDir(null), "shots").apply { mkdirs() }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val half = Bitmap.createScaledBitmap(bitmap.copy(Bitmap.Config.ARGB_8888, false), bitmap.width / 2, bitmap.height / 2, true)
        File(dir, "$name.jpg").outputStream().use { half.compress(Bitmap.CompressFormat.JPEG, 88, it) }
    }
}
