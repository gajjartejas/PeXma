package com.gajjartejas.expenses.ledger

import com.gajjartejas.expenses.core.model.BudgetPeriod
import com.gajjartejas.expenses.core.money.MoneyParser
import com.gajjartejas.expenses.core.money.ParseResult
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BudgetCurrencyTest {
    /** A budget outside the reporting currency stays incomplete until a value in the budget's own currency is saved. */
    @Test
    fun budgetInAnotherCurrencyCanBeCompleted() {
        LedgerFixture().run {
            val p = purchase(card(), 85_000, ist(2026, 10, 9))
            writer.records.saveBudget(
                BudgetDraft(uuid(), "Travel", 50_000, "USD", null, "Asia/Kolkata", BudgetPeriod.MONTHLY, LocalDate.of(2026, 10, 1), null),
            )
            val today = LocalDate.of(2026, 10, 20)
            val before = engine()
            assertEquals(listOf("INR", "USD"), before.valuationCurrencies())
            assertEquals(listOf(p.transactionId), before.pendingConversions("USD").map { it.id })
            assertTrue(before.budgetStatus(before.snapshot.budgets.single(), today).isIncomplete)

            writer.saveEquivalent(p.transactionId, "USD", 1_000)
            val after = engine()
            assertEquals(1_000, after.budgetStatus(after.snapshot.budgets.single(), today).spentMinor)
            assertTrue(after.pendingConversions("USD").isEmpty())
            // The reporting-currency total is untouched.
            assertEquals(85_000, after.total(com.gajjartejas.expenses.core.time.DateRange.monthOf(today)).netMinor)
        }
    }

    @Test
    fun overdrawnOpeningBalancesAreAllowedButNegativePaymentsAreNot() {
        assertEquals(ParseResult.Ok(-150_050), MoneyParser.parse("-1,500.50", "INR", allowNegative = true))
        assertEquals(ParseResult.Ok(-500), MoneyParser.parse("−5", "INR", allowNegative = true))
        assertTrue(MoneyParser.parse("-5", "INR") is ParseResult.Error)
        LedgerFixture().run {
            val overdrawn = bank(opening = -150_050)
            assertEquals(-150_050, snapshot().balanceOf(overdrawn))
        }
    }
}
