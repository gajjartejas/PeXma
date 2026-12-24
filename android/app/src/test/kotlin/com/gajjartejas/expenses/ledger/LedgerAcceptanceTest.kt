package com.gajjartejas.expenses.ledger

import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.reporting.Movement
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Requirement.md §23 acceptance example and the AGENTS.md reference purchase. */
class LedgerAcceptanceTest {
    private val october = DateRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31))

    @Test
    fun mouseAndKeyboardWithLinkedCashbackSurviveRestartAndArchive() {
        val file = File.createTempFile("ledger", ".db").apply { delete(); deleteOnExit() }
        val url = "jdbc:sqlite:${file.absolutePath}"
        val purchase: LedgerFixture.Purchase
        val cardId: String
        LedgerFixture(url).run {
            cardId = card(opening = 0)
            purchase = purchase(
                cardId, 139_800, ist(2026, 10, 22, 10),
                lines = listOf(item("Wireless mouse", 79_900), item("Keyboard", 59_900)),
            )
            cashback(cardId, 500, ist(2026, 10, 22, 10, 5), purchase.transactionId)
            driver.close()
        }

        // “After reopening the app”
        LedgerFixture(url).run {
            val engine = engine()
            val summary = engine.expenseSummary(purchase.expenseId)!!
            assertEquals(139_800, summary.paidMinor)
            assertEquals(500, summary.cashbackMinor)
            assertEquals(139_300, summary.netCostMinor)
            assertEquals(139_300, snapshot().balanceOf(cardId))
            assertEquals("Amount owed", snapshot().sourceById[cardId]!!.balanceLabel)

            val total = engine.total(october)
            assertEquals(139_300, total.netMinor)
            assertEquals(139_800, total.purchasesMinor)
            assertEquals(500, total.creditsMinor)
            assertFalse(total.isIncomplete)

            val rows = engine.activity(october)
            assertEquals(2, rows.size)
            val reward = rows.single { it.event.type == TransactionType.CASHBACK }
            assertEquals(Movement.IN, reward.movement)
            assertEquals(500, reward.amount.minor)
            assertEquals(-500L, reward.impact!!.signedMinor)

            val shopping = engine.byCategory(october).single()
            assertEquals(LedgerSeed.SHOPPING, shopping.categoryId)
            assertEquals(139_300, shopping.netMinor)

            // Archive hides the purchase but leaves balances and reports unchanged.
            writer.records.setExpenseArchived(purchase.expenseId, true)
            val after = engine()
            assertEquals(139_300, after.total(october).netMinor)
            assertEquals(139_300, after.snapshot.balanceOf(cardId))
            assertTrue(after.activity(october).isEmpty())
            assertEquals(139_300, after.expenseSummary(purchase.expenseId)!!.netCostMinor)
            driver.close()
        }
    }

    @Test
    fun itemsMustReconcileAndAFailedSaveLeavesNothing() {
        LedgerFixture().run {
            val cardId = card()
            val before = listOf("expense", "item", "financial_transaction", "account_entry", "platform").associateWith(::count)
            val error = runCatching {
                purchase(cardId, 140_000, ist(2026, 10, 22), lines = listOf(item("Wireless mouse", 79_900), item("Keyboard", 59_900)))
            }.exceptionOrNull()
            assertTrue(error is LedgerError)
            assertTrue(error!!.message!!.contains("₹1,398"))
            assertEquals(before, before.keys.associateWith(::count))
        }
    }

    @Test
    fun retryingAPurchaseWithTheSameIdsPostsOnce() {
        LedgerFixture().run {
            val cardId = card()
            val draft = PurchaseDraft(
                uuid(), uuid(), uuid(), "Coffee", LocalDate.of(2026, 10, 3), 25_000, "INR",
                Posting.posted(ist(2026, 10, 3)), cardId, categoryIds = listOf(LedgerSeed.FOOD),
            )
            writer.postPurchase(draft)
            writer.postPurchase(draft)
            assertEquals(1L, count("financial_transaction"))
            assertEquals(25_000, snapshot().balanceOf(cardId))
        }
    }

    @Test
    fun zeroItemPurchaseNeedsOnlyAmountAndAccount() {
        LedgerFixture().run {
            val bankId = bank()
            val p = purchase(bankId, 120_000, ist(2026, 10, 5), title = "Groceries", lines = emptyList(), categories = emptyList())
            val event = snapshot().eventById[p.transactionId]!!
            // A bank-funded payment records a method; UNKNOWN when none was chosen.
            assertEquals(LedgerSeed.UNKNOWN_METHOD_ID, event.entries.single().methodId)
            assertEquals(120_000, engine().total(october).netMinor)
            assertEquals("Uncategorized", engine().byCategory(october).single().name)
        }
    }
}
