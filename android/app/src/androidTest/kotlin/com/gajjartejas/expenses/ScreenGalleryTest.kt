package com.gajjartejas.expenses

import androidx.compose.ui.test.onRoot
import com.gajjartejas.expenses.core.model.EntityType
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.ui.theme.ThemeMode
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.navigation.*
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Opens every route in SCREENS.md against the reference ledger and saves a screenshot of each.
 * A crash, or a route missing from the graph, fails the test and names the screen.
 */
class ScreenGalleryTest : LedgerUiTest() {
    private fun walk(prefix: String, only: Set<String>? = null) {
        val failures = mutableListOf<String>()
        routes().filter { only == null || it.first.take(2) in only }.forEach { (name, route) ->
            runCatching {
                go(route)
                rule.onRoot().fetchSemanticsNode()
                shot("$prefix$name")
            }.onFailure { failures += "$name: ${it.message?.lineSequence()?.firstOrNull()}" }
        }
        assertTrue("Screens that failed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun everyScreenOpensInDark() { launch(ThemeMode.DARK); walk("dark-") }
    /** Twice the text size with wallpaper colors: the densest layouts must still show their amounts and actions. */
    @Test fun denseScreensHoldUpAtDoubleTextSize() {
        launch(ThemeMode.LIGHT, dynamic = true, fontScale = 2f)
        walk("big-", setOf("01", "03", "07", "10", "16", "18", "22", "25", "40"))
    }

    @Test fun everyScreenOpensInLight() { launch(ThemeMode.LIGHT); walk("light-") }
}
