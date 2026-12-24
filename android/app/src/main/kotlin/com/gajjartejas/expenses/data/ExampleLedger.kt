package com.gajjartejas.expenses.data

import com.gajjartejas.expenses.core.model.BudgetPeriod
import com.gajjartejas.expenses.core.model.Classification
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseNecessity
import com.gajjartejas.expenses.core.model.ExpensePredictability
import com.gajjartejas.expenses.core.model.ItemCategoryType
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.RecurringExpenseStatus
import com.gajjartejas.expenses.data.sync.SyncReplica
import com.gajjartejas.expenses.ledger.BudgetDraft
import com.gajjartejas.expenses.ledger.CashbackDraft
import com.gajjartejas.expenses.ledger.ItemDraft
import com.gajjartejas.expenses.ledger.LedgerSeed
import com.gajjartejas.expenses.ledger.LedgerWriter
import com.gajjartejas.expenses.ledger.MethodDraft
import com.gajjartejas.expenses.ledger.PlatformDraft
import com.gajjartejas.expenses.ledger.Posting
import com.gajjartejas.expenses.ledger.PurchaseDraft
import com.gajjartejas.expenses.ledger.PurchaseLine
import com.gajjartejas.expenses.ledger.RecurringDraft
import com.gajjartejas.expenses.ledger.SourceDraft
import com.gajjartejas.expenses.ledger.TemplateExpenseDraft
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The reference ledger from AGENTS.md, for demos and checking screens against the designs:
 * - 22 Oct 2026: ₹799 mouse + ₹599 keyboard (₹1,398) on a card with ₹0 opening balance, and a linked ₹5 cashback.
 * - 9 Oct 2026: a US$10 domain renewal from a USD account, its INR value still pending.
 * - November 2026: ₹700 by HDFC debit card and ₹300 by Google Pay UPI, both from HDFC Savings.
 * - A ₹5,000 monthly Shopping budget and a monthly streaming schedule.
 * Fixed IDs make loading it twice a no-op.
 */
object ExampleLedger {
    private const val CARD = "e73efbfe-5c05-4cde-8a0f-20d26cc201d8"
    private const val HDFC = "6e9daaac-2436-47c0-8050-d9115c0a222d"
    private const val USD = "760bf276-d629-43ce-8ec7-1c0fd9ea5e7f"
    private const val WALLET = "6fa2136b-02a4-4be9-887c-8cd394d282ca"
    private const val DEBIT = "dc4c38c7-68c4-43d4-8a3c-5ce83b8a55f6"
    private const val UPI = "860da3ce-66eb-4473-8e71-a6f538baff6e"
    private const val NEFT = "bf2fa4b3-1ce2-429a-8fd5-afde25a82a38"
    private const val AMAZON = "9b91f9ae-ba47-499f-bacc-c01f4dde375f"
    private const val NAMECHEAP = "6611fd11-48fe-48f6-8c6f-63a41af1056d"
    private const val APOLLO = "997e461a-9b76-40fc-991a-27a061978b32"
    private const val CAFE = "ece92f9d-9fa1-4089-a4e1-76399b6c25a1"
    private const val NETFLIX = "9a23b79f-fcc0-480c-97cd-ee344de556c6"
    private const val MOUSE = "f263db78-1d99-4aed-b3ce-17348da2a8dc"
    private const val KEYBOARD = "ad743517-12c4-4d7b-888a-d829c273dcb5"
    const val AMAZON_EXPENSE = "714b77d1-dec8-4bbf-95dd-33a5eaca6ec1"
    const val AMAZON_PURCHASE = "0fd4b084-f211-42b5-91b4-564a3bd19fc4"
    private const val AMAZON_ENTRY = "4c665ccd-559a-4e7f-9ead-d1855ef6f988"
    private const val CASHBACK = "1f0c9a52-7d3e-4b8a-9c61-2e4f8b7a5d10"
    private const val CASHBACK_ENTRY = "2a1d8b63-8e4f-4c9b-8d72-3f5a9c8b6e21"
    private const val CASHBACK_LINK = "3b2e9c74-9f5a-4dac-9e83-4a6bad9c7f32"
    private const val DOMAIN_EXPENSE = "4c3fad85-a06b-4ebd-af94-5b7cbead8a43"
    private const val DOMAIN_TX = "5d4abe96-b17c-4fce-b0a5-6c8dcfbe9b54"
    private const val DOMAIN_ENTRY = "6e5bcfa7-c28d-4adf-81b6-7d9ead0fac65"
    private const val PHARMACY_EXPENSE = "7f6cd0b8-d39e-4bea-92c7-8eafbe10bd76"
    private const val PHARMACY_TX = "8a7de1c9-e4af-4cfb-a3d8-9fb0cf21ce87"
    private const val PHARMACY_ENTRY = "9b8ef2da-f5b0-4d0c-b4e9-a0c1d032df98"
    private const val LUNCH_EXPENSE = "ac9f03eb-06c1-4e1d-85fa-b1d2e143e0a9"
    private const val LUNCH_TX = "bda014fc-17d2-4f2e-960b-c2e3f254f1ba"
    private const val LUNCH_ENTRY = "ceb1250d-28e3-4a3f-a71c-d3f40365a2cb"
    private const val BUDGET = "dfc2361e-39f4-4b40-b82d-e4051476b3dc"
    private const val STREAMING_TEMPLATE = "e0d3472f-4a05-4c51-893e-f5162587c4ed"
    private const val STREAMING_SCHEDULE = "f1e45830-5b16-4d62-9a4f-062736980dfe"

    /**
     * Every example record by kind. These are the only accounts, expenses and payments that can ever be deleted, on this
     * device and on the server, whose list in web/src/sync/example.ts must be the same.
     */
    val RECORDS: Map<String, List<String>> = mapOf(
        "payment_source" to listOf(CARD, HDFC, USD, WALLET),
        "payment_method" to listOf(DEBIT, UPI, NEFT),
        "platform" to listOf(AMAZON, NAMECHEAP, APOLLO, CAFE, NETFLIX),
        "item" to listOf(MOUSE, KEYBOARD),
        "expense" to listOf(AMAZON_EXPENSE, DOMAIN_EXPENSE, PHARMACY_EXPENSE, LUNCH_EXPENSE, STREAMING_TEMPLATE),
        "transaction" to listOf(AMAZON_PURCHASE, CASHBACK, DOMAIN_TX, PHARMACY_TX, LUNCH_TX),
        "relationship" to listOf(CASHBACK_LINK),
        "budget" to listOf(BUDGET),
        "recurring" to listOf(STREAMING_SCHEDULE),
    )
    private val allIds = RECORDS.values.flatten().toSet()
    fun owns(id: String): Boolean = id in allIds

    /**
     * True while there is something to remove: an example purchase or plan, even one that outlived the rest because another
     * device edited it, or an example account that no payment uses.
     */
    fun isLoaded(snapshot: LedgerSnapshot): Boolean =
        listOf("transaction", "expense").any { kind -> RECORDS.getValue(kind).any { it in snapshot.eventById || it in snapshot.expenseById } } ||
            snapshot.budgets.any { owns(it.id) } ||
            snapshot.sources.filter { owns(it.id) }.any { account -> snapshot.events.none { event -> event.entries.any { it.sourceId == account.id } } }

    /**
     * Deletes the example records and their history. Records of the user's own stay, and so does an example account,
     * merchant or item that one of them uses. Returns the names of those that stayed.
     */
    suspend fun remove(ledger: LedgerRepository, replica: SyncReplica): Result<List<String>> = ledger.write { removeFrom(this, replica) }

    fun removeFrom(writer: LedgerWriter, replica: SyncReplica): List<String> = writer.atomically {
        // The user's own cashback or refund on an example purchase loses its link first, so its category shares are recalculated.
        replica.linksTouching(RECORDS.getValue("transaction")).filterNot(::owns).forEach(writer::unlink)
        replica.deleteRecords(RECORDS)
    }

    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int) = LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant()

    private val electronicsNeed = Classification(ExpenseFrequency.ONE_TIME, ExpensePredictability.PLANNED, ExpenseNecessity.IMPORTANT)

    suspend fun load(ledger: LedgerRepository): Result<Unit> = ledger.write { loadInto(this) }

    fun loadInto(writer: LedgerWriter): Unit = writer.atomically {
        if (writer.eventExists(AMAZON_PURCHASE)) return@atomically
        if (RECORDS.getValue("expense").any(writer::expenseExists)) fail("Part of the example ledger is still here. Remove it, then load it again.")
        // One that a purchase of the user's own kept here is used again.
        fun newItem(draft: ItemDraft) = draft.takeUnless { writer.itemExists(it.id) }
        records.saveSource(SourceDraft(CARD, "ICICI Amazon Pay", PaymentSourceType.CREDIT_CARD, "INR", 0, "ICICI Bank", "4002", 20_000_000, 18, 5))
        records.saveSource(SourceDraft(HDFC, "HDFC Savings", PaymentSourceType.BANK_ACCOUNT, "INR", 5_000_000, "HDFC Bank", "7731"))
        records.saveSource(SourceDraft(WALLET, "Amazon Pay balance", PaymentSourceType.DIGITAL_WALLET, "INR", 0, "Amazon"))
        records.saveSource(SourceDraft(USD, "Wise USD", PaymentSourceType.BANK_ACCOUNT, "USD", 50_000, "Wise"))
        records.saveMethod(MethodDraft(DEBIT, "HDFC debit card", PaymentMethodType.DEBIT_CARD))
        records.saveMethod(MethodDraft(UPI, "Google Pay UPI", PaymentMethodType.UPI))
        records.saveMethod(MethodDraft(NEFT, "NEFT transfer", PaymentMethodType.BANK_TRANSFER))
        records.savePlatform(PlatformDraft(AMAZON, "Amazon", "https://www.amazon.in", "Online marketplace"))
        records.savePlatform(PlatformDraft(NAMECHEAP, "Namecheap", "https://www.namecheap.com", "Domain registrar"))
        records.savePlatform(PlatformDraft(APOLLO, "Apollo Pharmacy"))
        records.savePlatform(PlatformDraft(CAFE, "Corner Café"))
        records.savePlatform(PlatformDraft(NETFLIX, "Netflix", "https://www.netflix.com"))

        writer.postPurchase(
            PurchaseDraft(
                expenseId = AMAZON_EXPENSE, transactionId = AMAZON_PURCHASE, entryId = AMAZON_ENTRY,
                title = "Amazon order", date = LocalDate.of(2026, 10, 22), amountMinor = 139_800, currency = "INR",
                posting = Posting.posted(at(2026, 10, 22, 10, 15)), sourceId = CARD, platformId = AMAZON,
                description = "Mouse and keyboard for the home desk", categoryIds = listOf(LedgerSeed.SHOPPING),
                classification = electronicsNeed, isSubscription = false,
                lines = listOf(
                    PurchaseLine(MOUSE, newItem(ItemDraft(MOUSE, "Wireless mouse", "Logitech", ItemCategoryType.PHYSICAL, listOf(LedgerSeed.ELECTRONICS), electronicsNeed, weight = 99.0, weightUnit = com.gajjartejas.expenses.core.model.MeasurementUnit.GRAM)), 1.0, 79_900),
                    PurchaseLine(KEYBOARD, newItem(ItemDraft(KEYBOARD, "Keyboard", "Logitech", ItemCategoryType.PHYSICAL, listOf(LedgerSeed.ELECTRONICS), electronicsNeed)), 1.0, 59_900),
                ),
            ),
        )
        writer.recordCashback(CashbackDraft(CASHBACK, CASHBACK_ENTRY, CASHBACK_LINK, 500, CARD, Posting.posted(at(2026, 10, 22, 10, 20)), AMAZON_PURCHASE, description = "Amazon Pay cashback"))

        writer.postPurchase(
            PurchaseDraft(
                DOMAIN_EXPENSE, DOMAIN_TX, DOMAIN_ENTRY, "Domain renewal", LocalDate.of(2026, 10, 9), 1_000, "USD",
                Posting.posted(at(2026, 10, 9, 21, 0)), USD, platformId = NAMECHEAP, categoryIds = listOf(LedgerSeed.DOMAINS),
                classification = Classification(ExpenseFrequency.YEARLY, ExpensePredictability.PLANNED, ExpenseNecessity.ESSENTIAL), isSubscription = true,
            ),
        )
        writer.postPurchase(
            PurchaseDraft(
                PHARMACY_EXPENSE, PHARMACY_TX, PHARMACY_ENTRY, "Pharmacy", LocalDate.of(2026, 11, 3), 70_000, "INR",
                Posting.posted(at(2026, 11, 3, 18, 30)), HDFC, methodId = DEBIT, platformId = APOLLO, categoryIds = listOf(LedgerSeed.HEALTH),
                classification = Classification(ExpenseFrequency.ONE_TIME, ExpensePredictability.UNPLANNED, ExpenseNecessity.ESSENTIAL), isSubscription = false,
            ),
        )
        writer.postPurchase(
            PurchaseDraft(
                LUNCH_EXPENSE, LUNCH_TX, LUNCH_ENTRY, "Lunch", LocalDate.of(2026, 11, 4), 30_000, "INR",
                Posting.posted(at(2026, 11, 4, 13, 10)), HDFC, methodId = UPI, platformId = CAFE, categoryIds = listOf(LedgerSeed.RESTAURANTS),
                classification = Classification(ExpenseFrequency.ONE_TIME, ExpensePredictability.UNPLANNED, ExpenseNecessity.OPTIONAL), isSubscription = false,
            ),
        )
        records.saveBudget(BudgetDraft(BUDGET, "Shopping", 500_000, "INR", LedgerSeed.SHOPPING, "Asia/Kolkata", BudgetPeriod.MONTHLY, LocalDate.of(2026, 10, 1), null))
        records.createTemplateExpense(
            TemplateExpenseDraft(
                STREAMING_TEMPLATE, "Netflix subscription", NETFLIX, listOf(LedgerSeed.OTT),
                Classification(ExpenseFrequency.MONTHLY, ExpensePredictability.PLANNED, ExpenseNecessity.OPTIONAL), true,
            ),
            LocalDate.of(2026, 10, 5),
        )
        records.saveRecurring(
            RecurringDraft(
                STREAMING_SCHEDULE, STREAMING_TEMPLATE, 64_900, "INR", ExpenseFrequency.MONTHLY, null,
                LocalDate.of(2026, 10, 5), null, LocalDate.of(2027, 1, 5), CARD, true, RecurringExpenseStatus.ACTIVE, 3,
            ),
        )
    }
}
