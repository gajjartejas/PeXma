package com.gajjartejas.expenses.ledger

import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.model.BudgetPeriod
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.RecurringExpense
import com.gajjartejas.expenses.core.model.RecurringExpenseStatus
import com.gajjartejas.expenses.core.model.RelationshipType
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.reporting.ActivityFilter
import com.gajjartejas.expenses.reporting.QuickFilter
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** database/README “Financial writes” and the worked postings table. */
class LedgerRulesTest {
    private fun month(year: Int, m: Int) = DateRange.monthOf(LocalDate.of(year, m, 1))
    private fun shares(f: LedgerFixture, txId: String) = f.snapshot().eventById[txId]!!.allocations.associate { it.categoryId to it.amountMinor }

    @Test
    fun pendingCashbackCountsOnlyOncePosted() {
        LedgerFixture().run {
            val cardId = card()
            val p = purchase(cardId, 750_000, ist(2026, 3, 10))
            val reward = cashback(cardId, 500, ist(2026, 3, 12), p.transactionId, pending = true)
            assertEquals(750_000, engine().expenseSummary(p.expenseId)!!.netCostMinor)
            assertEquals(750_000, snapshot().balanceOf(cardId))
            writer.markPosted(reward, ist(2026, 3, 12))
            assertEquals(749_500, engine().expenseSummary(p.expenseId)!!.netCostMinor)
            assertEquals(749_500, snapshot().balanceOf(cardId))
        }
    }

    @Test
    fun workedPostingsMarchAprilMay() {
        LedgerFixture().run {
            val bankId = bank(opening = 10_000_000)
            val walletId = wallet()
            val p = purchase(
                bankId, 100_000, ist(2026, 3, 15), categories = listOf(LedgerSeed.GROCERIES, LedgerSeed.HOUSEHOLD),
                allocations = listOf(LedgerSeed.GROCERIES to 70_000, LedgerSeed.HOUSEHOLD to 30_000),
            )
            val reward = cashback(walletId, 500, ist(2026, 4, 2), p.transactionId)
            assertEquals(mapOf(LedgerSeed.GROCERIES to 350L, LedgerSeed.HOUSEHOLD to 150L), shares(this, reward))

            val e = engine()
            assertEquals(100_000, e.total(month(2026, 3)).netMinor)
            assertEquals(-500, e.total(month(2026, 4)).netMinor)
            val april = e.byCategory(month(2026, 4), parentsOnly = false).associate { it.categoryId to it.netMinor }
            assertEquals(-350L, april[LedgerSeed.GROCERIES])
            assertEquals(-150L, april[LedgerSeed.HOUSEHOLD])
            assertEquals(500, snapshot().balanceOf(walletId))

            val reversal = reversal(reward, 500, ist(2026, 5, 4))
            assertEquals(mapOf(LedgerSeed.GROCERIES to 350L, LedgerSeed.HOUSEHOLD to 150L), shares(this, reversal))
            val after = engine()
            assertEquals(500, after.total(month(2026, 5)).netMinor)
            assertEquals(100_000, after.expenseSummary(p.expenseId)!!.netCostMinor)
            assertEquals(0, snapshot().balanceOf(walletId))
            // Cumulative reversals cannot exceed the reward.
            assertThrows(LedgerError::class.java) { reversal(reward, 1, ist(2026, 5, 5)) }
        }
    }

    @Test
    fun partialReversalsAllocateAgainstRemainingShares() {
        LedgerFixture().run {
            val bankId = bank()
            val p = purchase(
                bankId, 100_000, ist(2026, 3, 15), categories = listOf(LedgerSeed.GROCERIES, LedgerSeed.HOUSEHOLD),
                allocations = listOf(LedgerSeed.GROCERIES to 70_000, LedgerSeed.HOUSEHOLD to 30_000),
            )
            val reward = cashback(bankId, 501, ist(2026, 4, 2), p.transactionId)
            // 501 × 0.7 = 350.7 → 351 by largest remainder; 150.3 → 150.
            assertEquals(mapOf(LedgerSeed.GROCERIES to 351L, LedgerSeed.HOUSEHOLD to 150L), shares(this, reward))
            val first = reversal(reward, 200, ist(2026, 5, 1))
            val second = reversal(reward, 301, ist(2026, 5, 2))
            val a = shares(this, first)
            val b = shares(this, second)
            assertEquals(200L, a.values.sum())
            assertEquals(351L, a.getValue(LedgerSeed.GROCERIES) + b.getValue(LedgerSeed.GROCERIES))
            assertEquals(150L, a.getValue(LedgerSeed.HOUSEHOLD) + b.getValue(LedgerSeed.HOUSEHOLD))
        }
    }

    @Test
    fun relinkingMovesSharesAndKeepsReceiptPeriod() {
        LedgerFixture().run {
            val cardId = card()
            val shoes = purchase(cardId, 200_000, ist(2026, 3, 1), categories = listOf(LedgerSeed.CLOTHING))
            val food = purchase(cardId, 100_000, ist(2026, 3, 2), categories = listOf(LedgerSeed.GROCERIES))
            val reward = cashback(cardId, 500, ist(2026, 4, 1), null)
            assertTrue(shares(this, reward).isEmpty())
            assertEquals(-500, engine().total(month(2026, 4)).netMinor)

            writer.linkCashback(reward, shoes.transactionId, uuid())
            assertEquals(mapOf(LedgerSeed.CLOTHING to 500L), shares(this, reward))
            writer.linkCashback(reward, food.transactionId, uuid())
            assertEquals(mapOf(LedgerSeed.GROCERIES to 500L), shares(this, reward))
            assertEquals(-500, engine().total(month(2026, 4)).netMinor)
            assertEquals(1, snapshot().links.count { it.sourceId == reward })
            assertEquals(99_500, engine().expenseSummary(food.expenseId)!!.netCostMinor)
            assertEquals(200_000, engine().expenseSummary(shoes.expenseId)!!.netCostMinor)
        }
    }

    @Test
    fun transfersAndCardRepaymentsAddNoSpending() {
        LedgerFixture().run {
            val bankId = bank(opening = 1_000_000)
            val usdId = bank("USD account", opening = 0, currency = "USD")
            val cardId = card()
            purchase(cardId, 139_800, ist(2026, 10, 22))
            writer.transfer(TransferDraft(uuid(), uuid(), uuid(), bankId, usdId, 850_000, 10_000, com.gajjartejas.expenses.ledger.Posting.posted(ist(2026, 10, 23))))
            writer.payCreditCard(CardPaymentDraft(uuid(), uuid(), uuid(), bankId, cardId, 139_800, com.gajjartejas.expenses.ledger.Posting.posted(ist(2026, 10, 25))))
            val e = engine()
            assertEquals(139_800, e.total(month(2026, 10)).netMinor)
            assertEquals(1_000_000 - 850_000 - 139_800, e.snapshot.balanceOf(bankId))
            assertEquals(10_000, e.snapshot.balanceOf(usdId))
            assertEquals(0, e.snapshot.balanceOf(cardId))
            assertEquals(3, e.activity(month(2026, 10)).size)
            assertThrows(LedgerError::class.java) {
                writer.transfer(TransferDraft(uuid(), uuid(), uuid(), bankId, bankId, 100, 100, com.gajjartejas.expenses.ledger.Posting.posted(ist(2026, 10, 26))))
            }
        }
    }

    @Test
    fun foreignPurchaseStaysIncompleteUntilEquivalentSaved() {
        LedgerFixture().run {
            val usdId = bank("USD account", opening = 50_000, currency = "USD")
            val p = purchase(usdId, 1_000, ist(2026, 10, 9), title = "Domain renewal", currency = "USD", categories = listOf(LedgerSeed.DOMAINS))
            assertEquals(49_000, snapshot().balanceOf(usdId))
            val before = engine().total(month(2026, 10))
            assertTrue(before.isIncomplete)
            assertEquals(0, before.netMinor)
            assertEquals(listOf(p.transactionId), engine().pendingConversions().map { it.id })

            writer.saveEquivalent(p.transactionId, "INR", 85_000)
            val after = engine()
            assertEquals(85_000, after.total(month(2026, 10)).netMinor)
            assertTrue(!after.total(month(2026, 10)).isIncomplete)
            assertEquals(0, after.total(month(2026, 11)).netMinor)
            assertEquals(49_000, after.snapshot.balanceOf(usdId))
            assertTrue(after.pendingConversions().isEmpty())
            assertEquals(LedgerSeed.DOMAINS, after.byCategory(month(2026, 10), parentsOnly = false).single().categoryId)
        }
    }

    @Test
    fun billedAmountInAccountCurrencyIsUsedDirectly() {
        LedgerFixture().run {
            val cardId = card()
            purchase(cardId, 1_000, ist(2026, 10, 9), currency = "USD", billed = 86_200)
            assertEquals(86_200, engine().total(month(2026, 10)).netMinor)
            assertEquals(86_200, snapshot().balanceOf(cardId))
            assertEquals("86.2", snapshot().events.single().conversion!!.exchangeRate)
        }
    }

    @Test
    fun filtersMatchAccountAndMethodOnTheSameEntry() {
        LedgerFixture().run {
            val hdfc = bank()
            val card = card()
            val debit = method("HDFC debit card", PaymentMethodType.DEBIT_CARD)
            val upi = method("Google Pay UPI", PaymentMethodType.UPI)
            purchase(hdfc, 70_000, ist(2026, 11, 3), title = "Pharmacy", methodId = debit, classification = NEED)
            purchase(hdfc, 30_000, ist(2026, 11, 4), title = "Lunch", methodId = upi, classification = WANT)
            purchase(card, 49_900, ist(2026, 11, 5), title = "Streaming", classification = WANT, subscription = true)
            val nov = month(2026, 11)
            val e = engine()
            assertEquals(149_900, e.total(nov).netMinor)
            assertEquals(30_000, e.total(nov, ActivityFilter(accountIds = setOf(hdfc), methodIds = setOf(upi))).netMinor)
            assertEquals(100_000, e.total(nov, ActivityFilter(methodIds = setOf(upi, debit))).netMinor)
            assertEquals(0, e.total(nov, ActivityFilter(accountIds = setOf(card), methodIds = setOf(upi))).netMinor)
            assertEquals(70_000, e.total(nov, ActivityFilter(QuickFilter.NEEDS)).netMinor)
            assertEquals(79_900, e.total(nov, ActivityFilter(QuickFilter.WANTS)).netMinor)
            assertEquals(49_900, e.total(nov, ActivityFilter(QuickFilter.SUBSCRIPTIONS)).netMinor)
            val methods = e.byMethod(nov).filter { it.sourceId == hdfc }.associate { it.methodName to it.netMinor }
            assertEquals(mapOf("HDFC debit card" to 70_000L, "Google Pay UPI" to 30_000L), methods)
        }
    }

    @Test
    fun linkedRewardInheritsPurchaseClassificationForQuickFilters() {
        LedgerFixture().run {
            val cardId = card()
            val p = purchase(cardId, 139_800, ist(2026, 10, 22), classification = WANT)
            cashback(cardId, 500, ist(2026, 10, 23), p.transactionId)
            val oct = month(2026, 10)
            assertEquals(139_300, engine().total(oct, ActivityFilter(QuickFilter.WANTS)).netMinor)
            assertEquals(0, engine().total(oct, ActivityFilter(QuickFilter.NEEDS)).netMinor)
            assertEquals(2, engine().activity(oct, ActivityFilter(QuickFilter.WANTS)).size)
            // Category filters include descendants: Shopping matches the purchase and its reward.
            assertEquals(139_300, engine().total(oct, ActivityFilter(categoryIds = setOf(LedgerSeed.SHOPPING))).netMinor)
        }
    }

    @Test
    fun rangeIncludesBothDaysInTheReportingTimeZone() {
        LedgerFixture().run {
            val cardId = card()
            purchase(cardId, 100, ist(2026, 10, 1, 0, 5), title = "First minute")
            purchase(cardId, 200, ist(2026, 10, 31, 23, 50), title = "Last minute")
            purchase(cardId, 400, ist(2026, 11, 1, 0, 10), title = "Next month")
            val e = engine()
            assertEquals(300, e.total(month(2026, 10)).netMinor)
            assertEquals(200, e.total(DateRange(LocalDate.of(2026, 10, 31), LocalDate.of(2026, 10, 31))).netMinor)
            assertEquals(400, e.total(month(2026, 11)).netMinor)
        }
    }

    @Test
    fun correctionRecordsALinkedAuditedDifference() {
        LedgerFixture().run {
            val cardId = card()
            val p = purchase(cardId, 139_800, ist(2026, 10, 22))
            cashback(cardId, 500, ist(2026, 10, 22, 13), p.transactionId)
            val correction = writer.correctPayment(CorrectionDraft(uuid(), uuid(), uuid(), p.transactionId, 138_800, "Price matched", ist(2026, 10, 24)))
            val snap = snapshot()
            val event = snap.eventById[correction]!!
            assertEquals(TransactionType.ADJUSTMENT, event.type)
            assertEquals(1_000, event.amountMinor)
            assertEquals(EntryDirection.CREDIT, event.direction)
            assertEquals(RelationshipType.ADJUSTMENT_OF, snap.linksFrom[correction]!!.single().type)
            val summary = engine().expenseSummary(p.expenseId)!!
            assertEquals(138_800, summary.currentPaidMinor)
            assertEquals(138_300, summary.netCostMinor)
            assertEquals(138_300, snap.balanceOf(cardId))
            assertEquals(138_300, engine().total(month(2026, 10)).netMinor)
            assertEquals(1, TestLedger.scalarLong(driver, "SELECT count(*) FROM audit_log WHERE entity_id = '${p.transactionId}' AND description LIKE '%Price matched%'"))
            // The original posting is preserved.
            assertEquals(139_800, snap.eventById[p.transactionId]!!.amountMinor)
        }
    }

    @Test
    fun splitCategoriesRecalculatesLinkedCashback() {
        LedgerFixture().run {
            val cardId = card()
            val p = purchase(cardId, 100_000, ist(2026, 10, 2), categories = listOf(LedgerSeed.GROCERIES))
            val reward = cashback(cardId, 500, ist(2026, 10, 3), p.transactionId)
            assertThrows(LedgerError::class.java) { writer.splitCategories(p.transactionId, listOf(LedgerSeed.GROCERIES to 60_000, LedgerSeed.HOUSEHOLD to 30_000)) }
            writer.splitCategories(p.transactionId, listOf(LedgerSeed.GROCERIES to 70_000, LedgerSeed.HOUSEHOLD to 30_000))
            assertEquals(mapOf(LedgerSeed.GROCERIES to 350L, LedgerSeed.HOUSEHOLD to 150L), shares(this, reward))
        }
    }

    @Test
    fun refundReducesSpendingOnReceiptAndIsCapped() {
        LedgerFixture().run {
            val cardId = card()
            val p = purchase(cardId, 139_800, ist(2026, 10, 22))
            writer.recordRefund(RefundDraft(uuid(), uuid(), uuid(), p.transactionId, 59_900, cardId, Posting.posted(ist(2026, 11, 2)), description = "Keyboard returned"))
            assertEquals(139_800, engine().total(month(2026, 10)).netMinor)
            assertEquals(-59_900, engine().total(month(2026, 11)).netMinor)
            assertEquals(79_900, engine().expenseSummary(p.expenseId)!!.netCostMinor)
            assertThrows(LedgerError::class.java) {
                writer.recordRefund(RefundDraft(uuid(), uuid(), uuid(), p.transactionId, 80_000, cardId, Posting.posted(ist(2026, 11, 3))))
            }
        }
    }

    @Test
    fun interestChargedCountsButInterestEarnedDoesNot() {
        LedgerFixture().run {
            val bankId = bank(opening = 0)
            val cardId = card()
            standalone(bankId, TransactionType.INTEREST, EntryDirection.CREDIT, 10_000, ist(2026, 10, 30))
            standalone(cardId, TransactionType.INTEREST, EntryDirection.DEBIT, 10_000, ist(2026, 10, 30))
            assertEquals(10_000, snapshot().balanceOf(bankId))
            assertEquals(10_000, snapshot().balanceOf(cardId))
            assertEquals(10_000, engine().total(month(2026, 10)).netMinor)
        }
    }

    @Test
    fun relationshipsRejectSelfLoopsAndCycles() {
        LedgerFixture().run {
            val bankId = bank()
            val a = purchase(bankId, 1_000, ist(2026, 10, 1)).transactionId
            val fee = standalone(bankId, TransactionType.BANK_FEE, EntryDirection.DEBIT, 100, ist(2026, 10, 1))
            val tax = standalone(bankId, TransactionType.TAX, EntryDirection.DEBIT, 18, ist(2026, 10, 1))
            assertThrows(LedgerError::class.java) { writer.link(LinkDraft(uuid(), a, a, RelationshipType.RELATED_TO)) }
            writer.link(LinkDraft(uuid(), fee, a, RelationshipType.FEE_FOR))
            writer.link(LinkDraft(uuid(), tax, fee, RelationshipType.TAX_ON))
            assertThrows(LedgerError::class.java) { writer.link(LinkDraft(uuid(), a, tax, RelationshipType.FEE_FOR)) }
            assertThrows(LedgerError::class.java) { writer.link(LinkDraft(uuid(), fee, a, RelationshipType.FEE_FOR)) }
            // Unlinking deletes neither transaction.
            val link = snapshot().linksFrom[tax]!!.single()
            writer.unlink(link.id)
            assertEquals(3, snapshot().events.size)
            assertEquals(2, TestLedger.scalarLong(driver, "SELECT count(*) FROM audit_log WHERE action = 'RELATIONSHIP_REMOVED'"))
        }
    }

    @Test
    fun cashbackLinkMustTargetAPurchase() {
        LedgerFixture().run {
            val bankId = bank()
            val fee = standalone(bankId, TransactionType.BANK_FEE, EntryDirection.DEBIT, 100, ist(2026, 10, 1))
            val reward = cashback(bankId, 50, ist(2026, 10, 2), null)
            assertThrows(LedgerError::class.java) { writer.linkCashback(reward, fee, uuid()) }
        }
    }

    @Test
    fun shoppingBudgetShowsRemainingAfterNetSpending() {
        LedgerFixture().run {
            val cardId = card()
            val p = purchase(cardId, 139_800, ist(2026, 10, 22), categories = listOf(LedgerSeed.ELECTRONICS))
            cashback(cardId, 500, ist(2026, 10, 22, 13), p.transactionId)
            val budgetId = writer.records.saveBudget(
                BudgetDraft(uuid(), "Shopping", 500_000, "INR", LedgerSeed.SHOPPING, "Asia/Kolkata", BudgetPeriod.MONTHLY, LocalDate.of(2026, 1, 1), null),
            )
            val e = engine()
            val status = e.budgetStatus(e.snapshot.budgets.single { it.id == budgetId }, LocalDate.of(2026, 10, 24))
            assertEquals(month(2026, 10), status.period)
            assertEquals(139_300, status.spentMinor)
            assertEquals(360_700, status.remainingMinor)
        }
    }

    @Test
    fun cardSetupRequiresExactlyFourDigits() {
        LedgerFixture().run {
            assertThrows(LedgerError::class.java) { card(lastFour = "41111") }
            assertThrows(LedgerError::class.java) { card(lastFour = "") }
            assertThrows(LedgerError::class.java) {
                writer.records.saveSource(SourceDraft(uuid(), "Card", com.gajjartejas.expenses.core.model.PaymentSourceType.CREDIT_CARD, "INR", 0, lastFour = "1234", billDay = 32))
            }
            assertNull(snapshot().sources.firstOrNull())
        }
    }

    @Test
    fun aScheduleListsThePaymentsRecordedForIt() {
        LedgerFixture().run {
            val card = card()
            val template = purchase(card, 64_900, ist(2026, 10, 1), title = "Netflix", platform = "Netflix")
            val platform = snapshot().expenseById.getValue(template.expenseId).platformId
            val schedule = RecurringExpense(
                id = uuid(), expenseId = template.expenseId, expectedAmountMinor = 64_900, currency = "INR", frequency = ExpenseFrequency.MONTHLY,
                customIntervalDays = null, startDate = LocalDate.of(2026, 10, 1), endDate = null, nextDueDate = LocalDate.of(2026, 11, 1),
                sourceId = card, autoRenewal = null, status = RecurringExpenseStatus.ACTIVE, reminderDaysBefore = null,
            )
            val november = LedgerFixture.Purchase(uuid(), uuid())
            writer.postPurchase(
                PurchaseDraft(
                    expenseId = november.expenseId, transactionId = november.transactionId, entryId = uuid(), title = "netflix ", date = LocalDate.of(2026, 11, 1),
                    amountMinor = 64_900, currency = "INR", posting = Posting.posted(ist(2026, 11, 1)), sourceId = card, platformId = platform, categoryIds = emptyList(),
                ),
            )
            purchase(card, 100, ist(2026, 11, 2), title = "Netflix", platform = "Another shop")
            assertEquals(listOf(november.transactionId, template.transactionId), engine().paymentsFor(schedule).map { it.id })
        }
    }
}
