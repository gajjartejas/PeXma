package com.gajjartejas.expenses.navigation

import android.os.Build
import android.view.RoundedCorner
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.unveilIn
import androidx.compose.animation.veilOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigationevent.NavigationEvent

private typealias Change = AnimatedContentTransitionScope<NavBackStackEntry>

/**
 * How screens follow each other. Going deeper, a screen slides in over the one before it. Going back, it slides off again
 * and uncovers that one, which moves along a little and gets brighter. A back gesture holds the screen by the finger, on
 * whichever side it began, and letting go finishes the movement or takes it back. The five tabs are side by side rather
 * than on top of each other, so choosing one only fades. Held by a finger, two half visible tabs could not be read, so that
 * gesture is the same everywhere.
 *
 * At the first screen there is nothing to uncover here, and Android shows its own way back to the home screen.
 */
@OptIn(ExperimentalAnimationApi::class)
internal object ScreenMotion {
    private const val MILLIS = 380
    private const val TAB_MILLIS = 220

    /** The screen behind travels a quarter of the way. */
    private const val BEHIND = 4
    private val shade = Color.Black.copy(alpha = 0.45f)

    /** Starts at once and settles gently, for a tap. Under a finger, movement has to be even. */
    private val settling = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    private fun <T> move(easing: Easing): FiniteAnimationSpec<T> = tween(MILLIS, easing = easing)

    private val NavBackStackEntry.isTab get() = TopLevel.entries.any { tab -> destination.hierarchy.any { it.hasRoute(tab.routeClass) } }
    private val Change.betweenTabs get() = initialState.isTab && targetState.isTab

    // Forward ---------------------------------------------------------------------------------------------------------------

    val enter: Change.() -> EnterTransition = {
        if (betweenTabs) fadeIn(tween(TAB_MILLIS)) else slideIntoContainer(SlideDirection.Start, move(settling))
    }

    /** The old screen stays whole beneath the new one until that covers it. */
    val exit: Change.() -> ExitTransition = {
        if (betweenTabs) ExitTransition.KeepUntilTransitionsFinished
        else slideOutOfContainer(SlideDirection.Start, move(settling)) { it / BEHIND } + veilOut(move(settling), shade)
    }

    // Back --------------------------------------------------------------------------------------------------------------------

    private fun Change.uncover(towards: SlideDirection, easing: Easing): EnterTransition =
        slideIntoContainer(towards, move(easing)) { it / BEHIND } + unveilIn(move(easing), shade)

    private fun Change.leave(towards: SlideDirection, easing: Easing): ExitTransition = slideOutOfContainer(towards, move(easing))

    val popEnter: Change.() -> EnterTransition = { if (betweenTabs) EnterTransition.None else uncover(SlideDirection.End, settling) }
    val popExit: Change.() -> ExitTransition = { if (betweenTabs) fadeOut(tween(TAB_MILLIS)) else leave(SlideDirection.End, settling) }

    /** From the right edge the finger moves to the left, and the screen goes with it. */
    private fun towards(edge: Int) = if (edge == NavigationEvent.EDGE_RIGHT) SlideDirection.Left else SlideDirection.Right

    val gestureEnter: Change.(Int) -> EnterTransition = { edge -> uncover(towards(edge), LinearEasing) }
    val gestureExit: Change.(Int) -> ExitTransition = { edge -> leave(towards(edge), LinearEasing) }

    // The moving sheet --------------------------------------------------------------------------------------------------------

    /** A page that covers what is behind it. While it moves, it has the rounded corners of the phone's own screen. */
    @Composable
    fun AnimatedContentScope.Page(content: @Composable () -> Unit) {
        val away by transition.animateFloat({ tween(MILLIS, easing = LinearEasing) }, label = "away") { if (it == EnterExitState.Visible) 0f else 1f }
        val corner = screenCorner()
        Surface(
            Modifier.fillMaxSize().graphicsLayer {
                val round = (away * ROUND_SOON).coerceAtMost(1f)
                clip = round > 0f
                shape = if (round > 0f) RoundedCornerShape(corner * round) else RectangleShape
            },
            color = MaterialTheme.colorScheme.background, content = content,
        )
    }

    private const val ROUND_SOON = 12f

    @Composable
    private fun screenCorner() = LocalView.current.let { view ->
        val density = LocalDensity.current
        remember(view, density) {
            val pixels = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) view.rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius else null
            with(density) { pixels?.takeIf { it > 0 }?.toDp() } ?: 20.dp
        }
    }
}

/** A screen that opens over another one. */
internal inline fun <reified Route : Any> NavGraphBuilder.screen(noinline content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit) =
    composable<Route> { entry -> with(ScreenMotion) { Page { content(entry) } } }

/** One of the five screens of the navigation bar. The bar belongs to the page, so it is already there when a back gesture uncovers it. */
internal inline fun <reified Route : Any> NavGraphBuilder.tab(nav: NavController, tab: TopLevel, noinline content: @Composable () -> Unit) =
    composable<Route> { with(ScreenMotion) { Page { TabScaffold(nav, tab, content) } } }
