package com.gajjartejas.expenses

import androidx.activity.BackEventCompat
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import com.gajjartejas.expenses.navigation.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Going back by gesture: the page follows the finger and shows where it leads before anything is decided. */
class PredictiveBackTest : LedgerUiTest() {
    private val dispatcher get() = rule.activity.onBackPressedDispatcher
    private val width get() = rule.onRoot().fetchSemanticsNode().size.width
    private val home = hasText("Net spending")

    /** As a finger does it: the start and each movement come in frames of their own. */
    private fun hold(progress: Float, edge: Int = BackEventCompat.EDGE_LEFT) {
        rule.runOnUiThread { dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 1000f, 0f, edge)) }
        rule.waitForIdle()
        rule.runOnUiThread { dispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 1000f, progress, edge)) }
        rule.waitForIdle()
    }
    private fun cancel() { rule.runOnUiThread { dispatcher.dispatchOnBackCancelled() }; rule.waitForIdle() }
    private fun letGo() { rule.runOnUiThread { dispatcher.onBackPressed() }; rule.waitForIdle() }
    private fun homes() = rule.onAllNodes(home).fetchSemanticsNodes().size

    /** How far the page has moved, as a part of the screen. The back arrow stands at its left edge; a few pages have a cross. */
    private fun moved(): Float {
        val arrow = rule.onAllNodes(hasContentDescription("Back") or hasContentDescription("Close")).fetchSemanticsNodes().first()
        return arrow.positionInRoot.x / width
    }

    @Test
    fun everyScreenFollowsTheFingerAndUncoversTheOneBefore() {
        launch()
        val failures = mutableListOf<String>()
        val tabs = TopLevel.entries.map { it.routeClass }
        routes().filter { (_, route) -> route::class != HomeRoute::class }.forEach { (name, route) ->
            runCatching {
                go(route)
                val isTab = route::class in tabs
                val before = homes()
                hold(0.5f)
                assertEquals("shows Home behind it", before + 1, homes())
                if (!isTab) assertEquals("half the way", 0.5f, moved(), 0.06f)
                cancel()
                assertEquals("covers Home again", before, homes())
                assertTrue("stays when the gesture is taken back", nav.currentDestination?.hierarchy?.any { it.hasRoute(route::class) } == true)
                if (!isTab) assertEquals("is back in place", 0f, moved(), 0.05f)
                hold(0.3f)
                letGo()
                assertTrue("goes back when let go", nav.currentDestination?.hasRoute(HomeRoute::class) == true)
            }.onFailure {
                failures += "$name: ${it.message?.lineSequence()?.firstOrNull()}"
                cancel()
                rule.runOnUiThread { nav.popBackStack(HomeRoute, inclusive = false) }
                rule.waitForIdle()
            }
        }
        assertTrue("Screens that failed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun fromTheRightEdgeThePageMovesLeft() {
        launch()
        go(SettingsRoute)
        hold(0.5f, BackEventCompat.EDGE_RIGHT)
        assertEquals(-0.5f, moved(), 0.06f)
        letGo()
        assertTrue(nav.currentDestination?.hasRoute(HomeRoute::class) == true)
    }

    @Test
    fun aSecondTapOnTheArrowDoesNotSkipAScreen() {
        launch()
        go(SettingsRoute)
        rule.mainClock.autoAdvance = false
        val arrow = rule.onNodeWithContentDescription("Back")
        arrow.performClick()
        rule.mainClock.advanceTimeBy(60)
        arrow.performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertTrue("Home is still there", nav.currentDestination?.hasRoute(HomeRoute::class) == true)
        assertEquals(1, homes())
    }
}
