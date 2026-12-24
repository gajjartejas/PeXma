package com.example.expenses.ledger

import com.example.expenses.core.time.DateRange
import com.example.expenses.data.ExampleLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The demo ledger must reproduce the numbers quoted in AGENTS.md and SCREENS.md. */
class ExampleLedgerTest {
    @Test
    fun referenceNumbersMatchTheDesigns() {
        LedgerFixture().run {
            ExampleLedger.loadInto(writer)
            ExampleLedger.loadInto(writer) // loading twice changes nothing
            val e = engine()
            val october = DateRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31))
            val oct = e.total(october)
            assertEquals(139_300, oct.netMinor)
            assertEquals(139_800, oct.purchasesMinor)
            assertEquals(1, oct.incompleteCount) // the US$10 domain until its INR value is saved

            val amazon = e.expenseSummary(ExampleLedger.AMAZON_EXPENSE)!!
            assertEquals(139_800, amazon.paidMinor)
            assertEquals(500, amazon.cashbackMinor)
            assertEquals(139_300, amazon.netCostMinor)
            val card = e.snapshot.sources.single { it.name == "ICICI Amazon Pay" }
            assertEquals(139_300, e.snapshot.balanceOf(card.id))

            val november = e.byMethod(DateRange.monthOf(LocalDate.of(2026, 11, 1))).associate { it.methodName to it.netMinor }
            assertEquals(70_000L, november["HDFC debit card"])
            assertEquals(30_000L, november["Google Pay UPI"])

            val budget = e.snapshot.budgets.single()
            assertEquals(360_700, e.budgetStatus(budget, LocalDate.of(2026, 10, 24)).remainingMinor)

            val domain = e.pendingConversions().single()
            writer.saveEquivalent(domain.id, "INR", 85_000)
            assertEquals(224_300, engine().total(october).netMinor)
            assertTrue(!engine().total(october).isIncomplete)
            assertEquals(1, snapshot().recurring.size)
        }
    }
}
