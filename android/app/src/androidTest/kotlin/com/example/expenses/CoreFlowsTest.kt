package com.example.expenses

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import com.example.expenses.core.time.DateRange
import com.example.expenses.data.ExampleLedger
import com.example.expenses.navigation.*
import com.example.expenses.reporting.ActivityFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Requirement.md §23 checks through the real screens. */
class CoreFlowsTest : LedgerUiTest() {
    private val snapshot get() = container.engine.value!!.snapshot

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
}
