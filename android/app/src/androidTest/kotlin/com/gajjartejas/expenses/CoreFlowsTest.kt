package com.gajjartejas.expenses

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.navigation.*
import com.gajjartejas.expenses.reporting.ActivityFilter
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Requirement.md §23 checks through the real screens. */
class CoreFlowsTest : LedgerUiTest() {
    @Test
    fun referenceNumbersAgreeAcrossScreens() {
        launch()
        waitText("₹1,393"); assertShown("+₹5")
        go(ExpenseDetailsRoute(ExampleLedger.AMAZON_EXPENSE))
        waitText("Net cost"); assertShown("₹1,398"); assertShown("₹1,393"); assertShown("−₹5")
        go(BudgetsRoute); waitText("₹3,607")
        go(AnalyticsRoute); waitText("₹1,393"); assertShown("₹1,398")
        container.reporting.setRange(DateRange.monthOf(LocalDate.of(2026, 11, 1)))
        go(MethodAnalyticsRoute); waitText("₹700"); assertShown("₹300")
    }

    @Test
    fun archivingThroughTheScreenKeepsTotals() {
        launch()
        val before = container.engine.value!!.total(october).netMinor
        val balances = snapshot.balances
        go(ExpenseDetailsRoute(ExampleLedger.AMAZON_EXPENSE))
        go(ArchiveExpenseRoute(ExampleLedger.AMAZON_EXPENSE))
        click("Archive expense")
        rule.waitUntil(8_000) { snapshot.expenseById.getValue(ExampleLedger.AMAZON_EXPENSE).isArchived }
        assertEquals(before, container.engine.value!!.total(october).netMinor)
        assertEquals(balances, snapshot.balances)
        assertTrue(container.engine.value!!.activity(october, ActivityFilter()).none { it.expenseId == ExampleLedger.AMAZON_EXPENSE })
        kotlinx.coroutines.runBlocking { container.ledger.records { setExpenseArchived(ExampleLedger.AMAZON_EXPENSE, false) } }
    }

    @Test
    fun cardSetupKeepsOnlyFourDigitsAndHasNoCvv() {
        launch()
        go(AddSourceRoute("CREDIT_CARD"))
        val digits = hasSetTextAction() and hasText("four digits", substring = true, ignoreCase = true)
        scrollTo(digits)
        val sources = snapshot.sources.size
        click("Save", substring = true) // empty form must not save
        assertEquals(sources, snapshot.sources.size)
        assertTrue(rule.onAllNodes(hasSetTextAction() and hasText("CVV", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theExampleLedgerCanBeRemovedAndLoadedAgain() {
        launch()
        go(MoreRoute)
        click("Remove example ledger")
        click("Remove example")
        // Look for the message first: it covers the last row, and on a slow device it is gone before the totals change.
        waitText("Example ledger removed")
        rule.waitUntil(8_000) { !ExampleLedger.isLoaded(snapshot) }
        assertTrue(snapshot.events.none { ExampleLedger.owns(it.id) } && snapshot.expenses.none { ExampleLedger.owns(it.id) })
        rule.mainClock.advanceTimeBy(5_000)
        rule.waitUntil(8_000) { rule.onAllNodes(hasText("Example ledger removed")).fetchSemanticsNodes().isEmpty() }
        click("Load example ledger")
        click("Load example")
        rule.waitUntil(8_000) { ExampleLedger.isLoaded(snapshot) }
        go(HomeRoute); waitText("₹1,393")
    }
}
