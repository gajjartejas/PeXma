package com.gajjartejas.expenses

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import com.gajjartejas.expenses.core.model.Classification
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseNecessity
import com.gajjartejas.expenses.core.model.ExpensePredictability
import com.gajjartejas.expenses.core.model.ItemCategoryType
import com.gajjartejas.expenses.core.model.LedgerEvent
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.RelationshipType
import com.gajjartejas.expenses.core.model.TransactionStatus
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.ledger.CashbackDraft
import com.gajjartejas.expenses.ledger.ItemDraft
import com.gajjartejas.expenses.ledger.LedgerSeed
import com.gajjartejas.expenses.ledger.LedgerWriter
import com.gajjartejas.expenses.ledger.Posting
import com.gajjartejas.expenses.ledger.PurchaseDraft
import com.gajjartejas.expenses.ledger.PurchaseLine
import com.gajjartejas.expenses.ledger.SourceDraft
import com.gajjartejas.expenses.navigation.*
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fills in each money form, presses its real save button and checks what reached the ledger. Every test uses its
 * own accounts, so the reference data and the other tests are unaffected.
 */
class MoneyFormsTest : LedgerUiTest() {
    private val tag = (System.nanoTime() % 1_000_000).toString()
    private val zone get() = container.settings.settings.value.zone
    private val today: LocalDate get() = LedgerDates.localDate(container.clock.now(), zone)
    private val allTime = DateRange(LocalDate.of(2020, 1, 1), LocalDate.of(2040, 1, 1))

    private lateinit var bank: String
    private lateinit var card: String
    private lateinit var wallet: String
    private lateinit var usd: String

    private fun id() = container.newId()
    private fun balance(source: String) = snapshot.balanceOf(source)
    private fun spending() = engine.total(allTime).netMinor
    private fun <T> write(block: LedgerWriter.() -> T): T = runBlocking { container.ledger.write(block).getOrThrow() }
    private fun eventsOn(source: String) = snapshot.events.filter { e -> e.entries.any { it.sourceId == source } }
    private fun shares(event: LedgerEvent) = event.allocations.associate { it.categoryId to it.amountMinor }

    private fun begin() {
        launch()
        fun source(name: String, type: PaymentSourceType, currency: String, opening: Long, lastFour: String? = null): String {
            val id = id()
            write { records.saveSource(SourceDraft(id, "$name $tag", type, currency, opening, lastFour = lastFour)) }
            return id
        }
        bank = source("Bank", PaymentSourceType.BANK_ACCOUNT, "INR", 10_000_000)
        card = source("Card", PaymentSourceType.CREDIT_CARD, "INR", 0, "1234")
        wallet = source("Wallet", PaymentSourceType.DIGITAL_WALLET, "INR", 0)
        usd = source("Dollars", PaymentSourceType.BANK_ACCOUNT, "USD", 0)
        await("accounts to load") { snapshot.sourceById.containsKey(usd) }
    }

    /** A ₹1,000 purchase on the card today, made of a ₹700 and a ₹300 item. */
    private fun purchase(source: String = card, currency: String = "INR", amount: Long = 100_000): LedgerEvent {
        val need = Classification(ExpenseFrequency.ONE_TIME, ExpensePredictability.PLANNED, ExpenseNecessity.IMPORTANT)
        fun line(name: String, price: Long) = id().let {
            PurchaseLine(it, ItemDraft(it, "$name $tag", category = ItemCategoryType.PHYSICAL, classification = need), 1.0, price)
        }
        val transaction = id()
        write {
            postPurchase(
                PurchaseDraft(
                    id(), transaction, id(), "Purchase $tag", today, amount, currency, Posting.posted(container.clock.now()), source,
                    categoryIds = listOf(LedgerSeed.GROCERIES), classification = need,
                    lines = if (currency == "INR") listOf(line("Kettle", 70_000), line("Lamp", 30_000)) else emptyList(),
                ),
            )
        }
        await("purchase to load") { snapshot.eventById.contains(transaction) }
        return snapshot.eventById.getValue(transaction)
    }

    private fun cashback(purchaseId: String?, amount: Long = 500, posted: Boolean = true): LedgerEvent {
        val transaction = id()
        val at = container.clock.now()
        write { recordCashback(CashbackDraft(transaction, id(), id(), amount, card, if (posted) Posting.posted(at) else Posting.pending(at), purchaseId)) }
        await("cashback to load") { snapshot.eventById.contains(transaction) }
        return snapshot.eventById.getValue(transaction)
    }

    // 36 · Transfer funds ------------------------------------------------------------------------

    @Test
    fun transferAcrossCurrenciesRecordsBothSidesAndTheFee() {
        begin()
        val before = spending()
        go(TransferRoute(bank))
        pick("To", "Dollars $tag")
        fill("Amount sent", "8500")
        fill("Amount received", "100")
        fill("Fee (optional)", "50")
        save("Record transfer")
        await("transfer") { balance(usd) == 10_000L }
        assertEquals(10_000_000L - 850_000 - 5_000, balance(bank))
        val transfer = eventsOn(usd).single()
        assertEquals(TransactionType.TRANSFER, transfer.type)
        val fee = snapshot.linksTo.getValue(transfer.id).single()
        assertEquals(RelationshipType.FEE_FOR, fee.type)
        assertEquals("Only the fee is spending", before + 5_000, spending())
    }

    @Test
    fun sameCurrencyTransferMirrorsTheAmountAndAddsNoSpending() {
        begin()
        val before = spending()
        go(TransferRoute(bank))
        saveRefused("Record transfer")
        pick("To", "Wallet $tag")
        fill("Amount sent", "1,250.50")
        save("Record transfer")
        await("transfer") { balance(wallet) == 125_050L }
        assertEquals(10_000_000L - 125_050, balance(bank))
        assertEquals(before, spending())
    }

    // 37 · Pay credit card -----------------------------------------------------------------------

    @Test
    fun payingTheFullAmountClearsTheCardWithoutSpending() {
        begin()
        purchase()
        val before = spending()
        go(PayCardRoute(card))
        pick("From account", "Bank $tag")
        click("Full amount owed", substring = true)
        save("Record payment")
        await("payment") { balance(card) == 0L }
        assertEquals(10_000_000L - 100_000, balance(bank))
        assertEquals(before, spending())
    }

    // 29 · Record transaction --------------------------------------------------------------------

    @Test
    fun standaloneEventsFollowTheirDirectionAndStatus() {
        begin()
        val before = spending()
        go(RecordTransactionRoute(bank)) // Interest on a bank account is earned: a credit, and not spending.
        fill("Amount", "100")
        save("Post transaction")
        await("interest") { balance(bank) == 10_010_000L }
        assertEquals(before, spending())

        go(RecordTransactionRoute(card))
        pick("Type", "Bank fee")
        fill("Amount", "20")
        click("Pending")
        save("Save as pending")
        await("pending fee") { eventsOn(card).size == 1 }
        val fee = eventsOn(card).single()
        assertEquals(TransactionStatus.PENDING, fee.status)
        assertEquals(EntryDirection.DEBIT, fee.direction)
        assertEquals(0L, balance(card))
        assertEquals(before, spending())

        // 30 · Transaction details: posting it later takes effect once.
        go(TransactionDetailsRoute(fee.id))
        click("Mark as posted")
        click("Post")
        await("posted fee") { balance(card) == 2_000L }
        assertEquals(before + 2_000, spending())
    }

    // 33, 34 · Cashback --------------------------------------------------------------------------

    @Test
    fun cashbackIsRecordedThenPartlyTakenBackAndCapped() {
        begin()
        val purchase = purchase()
        val before = spending()
        go(RecordCashbackRoute(purchase.id))
        saveRefused("Save cashback")
        pick("Receiving account", "Wallet $tag")
        fill("Amount", "5")
        save("Save cashback")
        await("cashback") { balance(wallet) == 500L }
        val reward = eventsOn(wallet).single()
        assertEquals(purchase.id, snapshot.linksFrom.getValue(reward.id).single().targetId)
        assertEquals(mapOf(LedgerSeed.GROCERIES to 500L), shares(reward))
        assertEquals(before - 500, spending())

        go(ReverseCashbackRoute(reward.id))
        fill("Amount taken back", "2")
        save("Take back cashback")
        await("reversal") { balance(wallet) == 300L }
        assertEquals(before - 300, spending())

        go(ReverseCashbackRoute(reward.id))
        fill("Amount taken back", "4")
        saveRefused("Take back cashback") // only ₹3 is left
        assertEquals(300L, balance(wallet))
        assertEquals(99_700L, engine.expenseSummary(purchase.expenseId!!)!!.netCostMinor)
    }

    // 32 · Link cashback -------------------------------------------------------------------------

    @Test
    fun anExistingCreditIsLinkedWithoutPostingAgain() {
        begin()
        val purchase = purchase()
        val reward = cashback(null)
        val before = spending()
        val owed = balance(card)
        go(LinkCashbackRoute(cashbackId = reward.id))
        fill("Search purchases", "Purchase $tag")
        choose("Purchase $tag")
        assertAboveKeyboard("Link cashback")
        save("Link cashback")
        await("link") { snapshot.linksFrom[reward.id]?.singleOrNull()?.targetId == purchase.id }
        assertEquals(before, spending())
        assertEquals(owed, balance(card))
        assertEquals(99_500L, engine.expenseSummary(purchase.expenseId!!)!!.netCostMinor)
        assertEquals(reward.postedDate, snapshot.eventById.getValue(reward.id).postedDate)
    }

    // 35 · Record refund -------------------------------------------------------------------------

    @Test
    fun refundingAnItemPrefillsItsPriceAndCannotExceedThePurchase() {
        begin()
        val purchase = purchase()
        val day = today.withDayOfMonth(1)
        go(RecordRefundRoute(purchase.id))
        choose("Lamp $tag")
        pickDay("Posting date", day)
        save("Record refund")
        await("refund") { balance(card) == 70_000L }
        val refund = eventsOn(card).single { it.type == TransactionType.REFUND }
        assertEquals(30_000L, refund.amountMinor)
        assertEquals("Returned Lamp $tag", refund.description)
        assertEquals("The chosen day is kept in the reporting zone", day, LedgerDates.localDate(refund.postedDate!!, zone))
        assertEquals(70_000L, engine.expenseSummary(purchase.expenseId!!)!!.netCostMinor)

        go(RecordRefundRoute(purchase.id))
        fill("Amount", "701")
        saveRefused("Record refund")
        assertEquals(70_000L, balance(card))
    }

    // 19 · Correct payment -----------------------------------------------------------------------

    @Test
    fun correctionsLinkTheDifferenceInEitherDirection() {
        begin()
        val purchase = purchase()
        go(CorrectPaymentRoute(purchase.id))
        fill("Corrected amount", "990")
        saveRefused("Record correction") // a reason is required
        fill("Reason", "Price matched")
        save("Record correction")
        await("credit correction") { balance(card) == 99_000L }

        go(CorrectPaymentRoute(purchase.id))
        fill("Corrected amount", "1015")
        fill("Reason", "Delivery charge")
        save("Record correction")
        await("debit correction") { balance(card) == 101_500L }
        val corrections = eventsOn(card).filter { it.type == TransactionType.ADJUSTMENT }.associate { it.direction to it.amountMinor }
        assertEquals(mapOf(EntryDirection.CREDIT to 1_000L, EntryDirection.DEBIT to 2_500L), corrections)
        assertEquals("The original posting is untouched", 100_000L, snapshot.eventById.getValue(purchase.id).amountMinor)
        assertEquals(101_500L, engine.expenseSummary(purchase.expenseId!!)!!.netCostMinor)
    }

    // 18 · Split categories ----------------------------------------------------------------------

    @Test
    fun splittingAPurchaseAlsoDividesItsCashback() {
        begin()
        val purchase = purchase()
        val reward = cashback(purchase.id)
        go(SplitCategoriesRoute(purchase.id))
        fillNth("Amount", 0, "700")
        click("Add category")
        pick("Category", "Household", index = 1)
        shot("dark-18-split-filled")
        save("Save split")
        await("split") { snapshot.eventById.getValue(purchase.id).allocations.size == 2 }
        assertEquals(mapOf(LedgerSeed.GROCERIES to 70_000L, LedgerSeed.HOUSEHOLD to 30_000L), shares(snapshot.eventById.getValue(purchase.id)))
        assertEquals(mapOf(LedgerSeed.GROCERIES to 350L, LedgerSeed.HOUSEHOLD to 150L), shares(snapshot.eventById.getValue(reward.id)))
    }

    // 17 · Edit expense --------------------------------------------------------------------------

    @Test
    fun editingAnExpenseMovesItsCategoryButNotItsAmount() {
        begin()
        val purchase = purchase()
        val before = spending()
        go(EditExpenseRoute(purchase.expenseId!!))
        fill("Title", "Renamed $tag")
        addChoice("Merchant", "Shop $tag", "Save merchant")
        search("Categories", "groceries")
        choose("Groceries")
        fill("Search categories", "health")
        choose("Health")
        click("Done")
        waitText("The whole purchase amount moves to Health")
        save("Save changes")
        await("edit") { snapshot.expenseById.getValue(purchase.expenseId!!).title == "Renamed $tag" }
        val expense = snapshot.expenseById.getValue(purchase.expenseId!!)
        assertEquals("Shop $tag", snapshot.platformById.getValue(expense.platformId!!).name)
        assertEquals(listOf(LedgerSeed.HEALTH), expense.categoryIds)
        assertEquals(mapOf(LedgerSeed.HEALTH to 100_000L), shares(snapshot.eventById.getValue(purchase.id)))
        assertEquals(before, spending())
        assertEquals(100_000L, balance(card))
    }

    // 31 · Related transactions ------------------------------------------------------------------

    @Test
    fun aTransactionIsLinkedThenUnlinkedWithoutLosingEither() {
        begin()
        val purchase = purchase()
        go(RecordTransactionRoute(card))
        pick("Type", "Bank fee")
        fill("Amount", "20")
        fill("Description (optional)", "Handling $tag")
        save("Post transaction")
        await("fee") { eventsOn(card).size == 2 }
        val fee = eventsOn(card).single { it.type == TransactionType.BANK_FEE }

        go(RelatedTransactionsRoute(purchase.id))
        click("Link transaction")
        pick("Relationship", "Fee for")
        fill("Search transactions", "Handling $tag")
        choose("Handling $tag")
        shot("dark-31-link-sheet")
        assertAboveKeyboard("Link")
        click("Link")
        await("link") { snapshot.linksFrom[fee.id]?.singleOrNull()?.type == RelationshipType.FEE_FOR }
        assertEquals(purchase.id, snapshot.linksFrom.getValue(fee.id).single().targetId)
        assertEquals("The fee joins the purchase's net cost", 102_000L, engine.expenseSummary(purchase.expenseId!!)!!.netCostMinor)
        assertEquals("Linking moves no money", 102_000L, balance(card))

        val unlink = hasContentDescription("Unlink", substring = true) and hasClickAction()
        await("link row") { rule.onAllNodes(unlink).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodes(unlink).onFirst().performClick()
        click("Unlink")
        await("unlink") { snapshot.linksFrom[fee.id].isNullOrEmpty() }
        assertEquals("Both transactions remain", 2, eventsOn(card).size)
        assertEquals(102_000L, balance(card))
        assertEquals(100_000L, engine.expenseSummary(purchase.expenseId!!)!!.netCostMinor)
    }

    // 44 · Save equivalent -----------------------------------------------------------------------

    @Test
    fun savingAnEquivalentCompletesTheTotalWithoutMovingMoney() {
        begin()
        val purchase = purchase(usd, "USD", 1_000)
        val before = engine.total(allTime)
        go(SaveEquivalentRoute(purchase.id))
        fill("INR equivalent", "850")
        assertShown("85 INR per USD")
        save("Save value")
        await("value") { engine.total(allTime).incompleteCount == before.incompleteCount - 1 }
        assertEquals(before.netMinor + 85_000, spending())
        assertEquals(-1_000L, balance(usd))
        assertEquals(1, eventsOn(usd).size)
    }

    // 39 · Record snapshot -----------------------------------------------------------------------

    @Test
    fun aSnapshotRecordsWhatWasSeenAndMovesNothing() {
        begin()
        purchase()
        val events = snapshot.events.size
        go(RecordSnapshotRoute(card))
        fill("Observed amount owed", "1050")
        save("Save snapshot")
        await("snapshot") { snapshot.snapshots.any { it.sourceId == card } }
        assertEquals(105_000L, snapshot.snapshots.single { it.sourceId == card }.balanceMinor)
        assertEquals(100_000L, balance(card))
        assertEquals(events, snapshot.events.size)
        go(SnapshotsRoute(card))
        assertShown("Differs by ₹50")
    }

    // 23, 24, 26 · Accounts ----------------------------------------------------------------------

    @Test
    fun accountsAndCardsAreSavedAndEdited() {
        begin()
        go(AddSourceRoute())
        fill("Name", "Overdrawn $tag")
        fill("Opening balance", "-1500.50")
        click("Save source")
        await("account") { snapshot.sources.any { it.name == "Overdrawn $tag" } }
        assertEquals(-150_050L, balance(snapshot.sources.single { it.name == "Overdrawn $tag" }.id))

        go(AddSourceRoute("CREDIT_CARD"))
        fill("Name", "New card $tag")
        fill("Last four digits", "98765432") // only four digits can ever be entered
        pick("Statement day", "18")
        pick("Payment due day", "5")
        fill("Credit limit (optional)", "50000")
        click("Save card")
        await("card") { snapshot.sources.any { it.name == "New card $tag" } }
        val saved = snapshot.sources.single { it.name == "New card $tag" }
        assertEquals(4, saved.maskedNumber!!.length)
        assertEquals(18 to 5, saved.billDay to saved.dueDay)
        assertEquals(5_000_000L, saved.creditLimitMinor)
        assertTrue(saved.isLiability)

        purchase()
        go(EditSourceRoute(card))
        fill("Name", "Renamed card $tag")
        save("Save changes")
        await("rename") { snapshot.sourceById.getValue(card).name == "Renamed card $tag" }
        assertEquals(100_000L, balance(card))
        assertNull(snapshot.sourceById.getValue(card).archivedAt)
    }
}
