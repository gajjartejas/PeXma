package com.gajjartejas.expenses

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.navigation.AccountDetailsRoute
import com.gajjartejas.expenses.navigation.AuditHistoryRoute
import com.gajjartejas.expenses.navigation.EditMerchantRoute
import com.gajjartejas.expenses.navigation.EditRecurringRoute
import com.gajjartejas.expenses.navigation.ExpensesRoute
import com.gajjartejas.expenses.navigation.SearchRoute
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opens every screen of a ledger with about a hundred thousand purchases, and reports how long each takes to show its
 * content and how long it holds up the main thread. Skipped unless the test app holds such a ledger: see
 * database/README.md.
 */
class LargeLedgerScreensTest : LedgerUiTest() {
    private val report = StringBuilder()
    private val slow = mutableListOf<String>()
    private val loading = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)

    /**
     * Runs [action], waits until nothing is loading, and notes the time and the longest time the main thread was busy.
     * Android calls an app frozen after 5 seconds, so that is the limit even on a slow emulator.
     */
    private fun time(name: String, limit: Long = 5_000, action: () -> Unit) {
        val main = Handler(Looper.getMainLooper())
        val worst = AtomicLong()
        var running = true
        val watch = thread {
            while (running) {
                val asked = SystemClock.uptimeMillis()
                val answered = CountDownLatch(1)
                main.post { answered.countDown() }
                answered.await()
                worst.accumulateAndGet(SystemClock.uptimeMillis() - asked, ::maxOf)
                Thread.sleep(4)
            }
        }
        val start = SystemClock.uptimeMillis()
        action()
        rule.waitUntil(60_000) { rule.onAllNodes(loading).fetchSemanticsNodes().isEmpty() }
        rule.waitForIdle()
        val took = SystemClock.uptimeMillis() - start
        running = false
        watch.join()
        report.append("%-34s ready %5d ms, main thread busy %5d ms\n".format(name, took, worst.get()))
        if (worst.get() > limit) slow += "$name ${worst.get()} ms"
    }

    @Test
    fun everyScreenStaysResponsive() {
        val snapshot = runBlocking { withTimeout(180_000) { container.ledger.snapshot.filterNotNull().first() } }
        assumeTrue("needs a large ledger", snapshot.events.size > 50_000)
        launch()
        val account = snapshot.sources.first { it.name.startsWith("Load test account") }.id
        for ((period, range) in listOf(
            "month" to DateRange(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)),
            "ten years" to DateRange(LocalDate.of(2017, 1, 1), LocalDate.of(2026, 12, 31)),
        )) {
            container.reporting.setRange(range)
            val extra = listOf(
                "large account" to AccountDetailsRoute(account), "whole history" to AuditHistoryRoute(), "new schedule" to EditRecurringRoute(),
                "large merchant" to EditMerchantRoute(snapshot.platforms.first { it.name == "Merchant 1" }.id),
            )
            for ((name, route) in routes() + extra) time("$period $name") { go(route) }
        }
        time("search one letter at a time") {
            go(SearchRoute)
            for (text in listOf("o", "or", "ord", "orde", "order", "order 9999")) rule.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(text)
        }
        time("scroll through ten years") {
            go(ExpensesRoute)
            waitText("entries")
            for (index in listOf(100, 1_500, 5_000)) rule.onAllNodes(hasScrollAction()).onFirst().performScrollToIndex(index)
        }
        val before = container.engine.value!!.snapshot
        time("save one change") {
            runBlocking { container.ledger.records { setExpenseArchived(before.expenses[50_000].id, true) }.getOrThrow() }
            rule.waitUntil(30_000) { container.engine.value!!.snapshot !== before }
        }
        runBlocking { container.ledger.records { setExpenseArchived(before.expenses[50_000].id, false) } }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("report", report.toString()) })
        assertTrue("the main thread was held up: $slow", slow.isEmpty())
    }
}
