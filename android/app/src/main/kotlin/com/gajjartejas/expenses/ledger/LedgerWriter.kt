package com.gajjartejas.expenses.ledger

import com.gajjartejas.expenses.core.model.AuditAction
import com.gajjartejas.expenses.core.model.EntityType
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.ExpenseStatus
import com.gajjartejas.expenses.core.model.PaymentSourceStatus
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.core.model.RelationshipType
import com.gajjartejas.expenses.core.model.TransactionStatus
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.money.Allocation
import com.gajjartejas.expenses.core.money.Currencies
import com.gajjartejas.expenses.core.money.LineMath
import com.gajjartejas.expenses.core.money.MAX_SAFE_MINOR
import com.gajjartejas.expenses.core.money.MoneyFormatter
import com.gajjartejas.expenses.core.time.Clock
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.db.Account_entry
import com.gajjartejas.expenses.db.Financial_transaction
import com.gajjartejas.expenses.db.LedgerDb
import com.gajjartejas.expenses.db.Payment_source
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Transaction types whose posted amount can change spending. */
internal val SPENDING_TYPES = setOf(
    TransactionType.PURCHASE, TransactionType.CASHBACK, TransactionType.TAX, TransactionType.BANK_FEE,
    TransactionType.FOREX_FEE, TransactionType.REFUND, TransactionType.REVERSAL, TransactionType.INTEREST,
    TransactionType.ADJUSTMENT,
)

/**
 * The only writer of financial events. Every public method runs in one SQLite write transaction
 * (BEGIN IMMEDIATE on Android): it writes the related rows, validates the whole event, writes the audit
 * record and commits. Any [LedgerError] or SQL constraint failure rolls everything back.
 *
 * Callers pass pre-generated IDs. Repeating a call with the same IDs finds the existing event and does not
 * apply the movement twice.
 */
class LedgerWriter(
    private val db: LedgerDb,
    private val clock: Clock = Clock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
    private val reportingCurrency: () -> String = { "INR" },
) {
    private val ledger get() = db.ledgerQueries
    private val accounts get() = db.accountsQueries
    private val expenses get() = db.expensesQueries
    private val catalog get() = db.catalogQueries
    private val library get() = db.libraryQueries

    val records = RecordsWriter(db, clock, ids, this)

    fun eventExists(id: String): Boolean = ledger.transactionById(id).executeAsOneOrNull() != null

    fun itemExists(id: String): Boolean = catalog.itemById(id).executeAsOneOrNull() != null

    fun expenseExists(id: String): Boolean = expenses.expenseById(id).executeAsOneOrNull() != null

    fun sourceExists(id: String): Boolean = accounts.sourceById(id).executeAsOneOrNull() != null

    // ---------------------------------------------------------------------------------------------
    // Purchases

    fun postPurchase(draft: PurchaseDraft): String = write {
        ledger.transactionById(draft.transactionId).executeAsOneOrNull()?.let { existing ->
            if (existing.expense_id == draft.expenseId && existing.type == TransactionType.PURCHASE.name) return@write draft.expenseId
            fail("This purchase was already saved differently")
        }
        val title = draft.title.trim().ifEmpty { fail("Enter a title") }
        validateAmount(draft.amountMinor)
        validateCurrency(draft.currency)
        validatePosting(draft.posting)
        val source = usableSource(draft.sourceId)
        val entryAmount = when {
            source.currency == draft.currency -> draft.amountMinor
            draft.billedAmountMinor == null -> fail("Enter the amount billed in ${source.currency}")
            else -> draft.billedAmountMinor.also(::validateAmount)
        }
        val methodId = resolveMethod(source, draft.methodId)

        // Item lines must reconcile with the amount paid before anything is posted.
        if (draft.lines.isNotEmpty()) {
            val totals = draft.lines.map { line ->
                if (line.quantity <= 0.0) fail("Quantities must be above zero")
                val price = line.unitPriceMinor ?: fail("Enter a unit price for every item")
                if (price < 0) fail("Unit prices cannot be negative")
                val discount = line.discountMinor ?: 0
                if (discount < 0) fail("Discounts cannot be negative")
                val total = LineMath.lineTotal(line.quantity, price, discount)!!
                if (total < 0) fail("A discount is larger than its line")
                total
            }
            val sum = totals.sum()
            if (sum != draft.amountMinor) {
                fail(
                    "Items total ${MoneyFormatter.format(sum, draft.currency)} but the amount paid is " +
                        "${MoneyFormatter.format(draft.amountMinor, draft.currency)}. Reconcile before saving.",
                )
            }
            if (draft.lines.map { it.itemId }.toSet().size != draft.lines.size) fail("Each item can appear once per purchase")
        }

        val allocations = resolveAllocations(draft.categoryIds, draft.allocations, draft.amountMinor)
        val ts = now()

        val platformId = draft.newPlatform?.let { p ->
            val name = p.name.trim().ifEmpty { fail("Enter a merchant name") }
            catalog.insertPlatform(p.id, name, p.website, null, null, null, ts, ts)
            audit(EntityType.PLATFORM, p.id, AuditAction.CREATED, new = buildJsonObject { put("name", name) })
            p.id
        } ?: draft.platformId

        draft.lines.mapNotNull { it.newItem }.forEach { records.insertItem(it, ts) }

        val classification = draft.classification
        expenses.insertExpense(
            id = draft.expenseId, title = title, date = Iso.date(draft.date), platformId = platformId,
            frequency = classification?.frequency?.name, predictability = classification?.predictability?.name,
            necessity = classification?.necessity?.name, description = draft.description?.trim()?.ifEmpty { null },
            status = if (draft.posting.status == TransactionStatus.POSTED) ExpenseStatus.COMPLETED.name else ExpenseStatus.ACTIVE.name,
            createdAt = ts, updatedAt = ts, isSubscription = draft.isSubscription?.let { if (it) 1L else 0L },
        )
        draft.lines.forEach { line ->
            catalog.itemById(line.itemId).executeAsOneOrNull() ?: fail("An item in this purchase no longer exists")
            expenses.insertExpenseItem(draft.expenseId, line.itemId, line.quantity, line.unitPriceMinor, draft.currency, line.discountMinor, line.notes)
        }
        draft.categoryIds.distinct().forEach { expenses.insertExpenseCategory(draft.expenseId, it) }
        draft.attachments.forEach { a ->
            records.insertAttachment(a, ts)
            expenses.insertExpenseAttachment(ids.next(), draft.expenseId, a.id, ts, ts)
        }

        insertEvent(
            id = draft.transactionId, type = TransactionType.PURCHASE, amount = draft.amountMinor, currency = draft.currency,
            posting = draft.posting, expenseId = draft.expenseId, description = title, externalId = draft.externalId, ts = ts,
        )
        ledger.insertEntry(draft.entryId, draft.transactionId, source.id, EntryDirection.DEBIT.name, entryAmount, source.currency, methodId, ts, ts)
        if (source.currency != draft.currency) {
            ledger.insertConversion(
                draft.transactionId, draft.amountMinor, draft.currency, entryAmount, source.currency,
                exchangeRate(draft.amountMinor, draft.currency, entryAmount, source.currency),
                Iso.instant(draft.posting.postedInstant ?: draft.posting.transactionInstant), "Billed amount",
            )
        }
        draft.categoryIds.distinct().forEach { ledger.insertTransactionCategory(draft.transactionId, it) }
        writeAllocations(draft.transactionId, draft.currency, allocations, ts)
        addPendingValuations(draft.transactionId, draft.currency, setOf(source.currency))

        audit(
            EntityType.EXPENSE, draft.expenseId, AuditAction.CREATED,
            new = buildJsonObject {
                put("title", title)
                put("amountMinor", draft.amountMinor)
                put("currency", draft.currency)
                put("items", draft.lines.size)
            },
            description = "Purchase saved",
        )
        audit(EntityType.TRANSACTION, draft.transactionId, AuditAction.CREATED, new = eventJson(draft.transactionId), description = postingLabel(draft.posting))
        draft.expenseId
    }

    // ---------------------------------------------------------------------------------------------
    // Cashback

    fun recordCashback(draft: CashbackDraft): String = write {
        if (ledger.transactionById(draft.transactionId).executeAsOneOrNull() != null) return@write draft.transactionId
        validateAmount(draft.amountMinor)
        validatePosting(draft.posting)
        val source = usableSource(draft.sourceId)
        val methodId = draft.methodId?.let { resolveMethod(source, it) }
        val purchase = draft.purchaseId?.let { purchase(it) }
        val ts = now()
        val description = draft.description?.trim()?.ifEmpty { null }
            ?: purchase?.let { "Cashback for ${it.description ?: "purchase"}" } ?: "Cashback"
        insertEvent(draft.transactionId, TransactionType.CASHBACK, draft.amountMinor, source.currency, draft.posting, null, description, null, ts)
        ledger.insertEntry(draft.entryId, draft.transactionId, source.id, EntryDirection.CREDIT.name, draft.amountMinor, source.currency, methodId, ts, ts)
        addPendingValuations(draft.transactionId, source.currency, setOf(source.currency))
        audit(EntityType.TRANSACTION, draft.transactionId, AuditAction.CREATED, new = eventJson(draft.transactionId), description = postingLabel(draft.posting))
        if (purchase != null) {
            insertLink(draft.linkId, draft.transactionId, purchase.id, RelationshipType.CASHBACK_FOR, null, ts)
            reallocateCashback(draft.transactionId, ts)
        }
        draft.transactionId
    }

    /** Links (or relinks) an existing credit to a purchase. The credit keeps its receipt date and posts only once. */
    fun linkCashback(cashbackId: String, purchaseId: String, linkId: String): Unit = write {
        val cashback = event(cashbackId)
        if (cashback.type != TransactionType.CASHBACK.name) fail("Only a cashback credit can be linked to a purchase")
        purchase(purchaseId)
        val existing = ledger.relationshipsFrom(cashbackId).executeAsList().firstOrNull { it.type == RelationshipType.CASHBACK_FOR.name }
        if (existing?.target_transaction_id == purchaseId) return@write
        val ts = now()
        existing?.let { removeLink(it.id, "Cashback moved to another purchase") }
        insertLink(linkId, cashbackId, purchaseId, RelationshipType.CASHBACK_FOR, null, ts)
        reallocateCashback(cashbackId, ts)
    }

    fun unlinkCashback(cashbackId: String): Unit = write {
        val existing = ledger.relationshipsFrom(cashbackId).executeAsList().firstOrNull { it.type == RelationshipType.CASHBACK_FOR.name }
            ?: return@write
        val ts = now()
        removeLink(existing.id, "Cashback unlinked")
        reallocateCashback(cashbackId, ts)
    }

    fun reverseCashback(draft: ReversalDraft): String = write {
        if (ledger.transactionById(draft.transactionId).executeAsOneOrNull() != null) return@write draft.transactionId
        val cashback = event(draft.cashbackId)
        if (cashback.type != TransactionType.CASHBACK.name) fail("Only cashback can be reversed here")
        if (cashback.status != TransactionStatus.POSTED.name) fail("Cashback must be posted before it can be taken back")
        validateAmount(draft.amountMinor)
        validatePosting(draft.posting)
        val remaining = cashback.amount_minor - reversedAmount(cashback.id)
        if (draft.amountMinor > remaining) {
            fail("Only ${MoneyFormatter.format(remaining, cashback.currency)} of this cashback can still be taken back")
        }
        val receivedOn = ledger.entriesForTransaction(cashback.id).executeAsList().first()
        val source = usableSource(draft.sourceId ?: receivedOn.payment_source_id)
        if (source.currency != cashback.currency) fail("Take cashback back from an account in ${cashback.currency}")
        val ts = now()
        insertEvent(
            draft.transactionId, TransactionType.REVERSAL, draft.amountMinor, cashback.currency, draft.posting, null,
            draft.description?.trim()?.ifEmpty { null } ?: "Cashback taken back", null, ts,
        )
        ledger.insertEntry(draft.entryId, draft.transactionId, source.id, EntryDirection.DEBIT.name, draft.amountMinor, source.currency, receivedOn.payment_method_id, ts, ts)
        addPendingValuations(draft.transactionId, cashback.currency, setOf(source.currency))
        audit(EntityType.TRANSACTION, draft.transactionId, AuditAction.CREATED, new = eventJson(draft.transactionId), description = postingLabel(draft.posting))
        insertLink(draft.linkId, draft.transactionId, cashback.id, RelationshipType.REVERSAL_OF, null, ts)
        reallocateCashback(cashback.id, ts)
        draft.transactionId
    }

    // ---------------------------------------------------------------------------------------------
    // Refunds and corrections

    fun recordRefund(draft: RefundDraft): String = write {
        if (ledger.transactionById(draft.transactionId).executeAsOneOrNull() != null) return@write draft.transactionId
        val purchase = purchase(draft.purchaseId)
        validateAmount(draft.amountMinor)
        validatePosting(draft.posting)
        val source = usableSource(draft.sourceId)
        if (source.currency != purchase.currency) fail("Receive the refund in an account in ${purchase.currency}")
        val refunded = linkedTotal(purchase.id, RelationshipType.REFUND_OF)
        val refundable = netPaid(purchase) - refunded
        if (draft.amountMinor > refundable) fail("Only ${MoneyFormatter.format(refundable, purchase.currency)} can still be refunded")
        val methodId = draft.methodId?.let { resolveMethod(source, it) }
        val ts = now()
        insertEvent(
            draft.transactionId, TransactionType.REFUND, draft.amountMinor, purchase.currency, draft.posting, null,
            draft.description?.trim()?.ifEmpty { null } ?: "Refund for ${purchase.description ?: "purchase"}", null, ts,
        )
        ledger.insertEntry(draft.entryId, draft.transactionId, source.id, EntryDirection.CREDIT.name, draft.amountMinor, source.currency, methodId, ts, ts)
        writeAllocations(draft.transactionId, purchase.currency, proportional(purchase.id, purchase.currency, draft.amountMinor), ts)
        addPendingValuations(draft.transactionId, purchase.currency, setOf(source.currency))
        audit(EntityType.TRANSACTION, draft.transactionId, AuditAction.CREATED, new = eventJson(draft.transactionId), description = postingLabel(draft.posting))
        insertLink(draft.linkId, draft.transactionId, purchase.id, RelationshipType.REFUND_OF, null, ts)
        draft.transactionId
    }

    /**
     * Corrects a posted purchase amount with a linked ADJUSTMENT for the difference, leaving the original posting intact.
     * Reducing ₹1,398 to ₹1,388 records a ₹10 credit on the same account.
     */
    fun correctPayment(draft: CorrectionDraft): String = write {
        if (ledger.transactionById(draft.transactionId).executeAsOneOrNull() != null) return@write draft.transactionId
        val purchase = purchase(draft.purchaseId)
        if (purchase.status != TransactionStatus.POSTED.name) fail("Only a posted payment can be corrected")
        validateAmount(draft.correctedAmountMinor)
        val reason = draft.reason.trim().ifEmpty { fail("Enter a reason for the correction") }
        val current = netPaid(purchase)
        val difference = draft.correctedAmountMinor - current
        if (difference == 0L) fail("The corrected amount matches the current amount")
        val entry = ledger.entriesForTransaction(purchase.id).executeAsList().first()
        val source = usableSource(entry.payment_source_id)
        if (source.currency != purchase.currency) fail("Corrections are only supported when the account currency matches the purchase")
        val ts = now()
        val magnitude = kotlin.math.abs(difference)
        val direction = if (difference > 0) EntryDirection.DEBIT else EntryDirection.CREDIT
        insertEvent(
            draft.transactionId, TransactionType.ADJUSTMENT, magnitude, purchase.currency, Posting.posted(draft.postedInstant),
            null, "Correction: $reason", null, ts,
        )
        ledger.insertEntry(draft.entryId, draft.transactionId, source.id, direction.name, magnitude, source.currency, entry.payment_method_id, ts, ts)
        writeAllocations(draft.transactionId, purchase.currency, proportional(purchase.id, purchase.currency, magnitude), ts)
        addPendingValuations(draft.transactionId, purchase.currency, setOf(source.currency))
        insertLink(draft.linkId, draft.transactionId, purchase.id, RelationshipType.ADJUSTMENT_OF, reason, ts)
        audit(EntityType.TRANSACTION, draft.transactionId, AuditAction.CREATED, new = eventJson(draft.transactionId), description = "Correction posted")
        audit(
            EntityType.TRANSACTION, purchase.id, AuditAction.UPDATED,
            previous = buildJsonObject { put("amountPaidMinor", current) },
            new = buildJsonObject { put("amountPaidMinor", draft.correctedAmountMinor); put("correctionId", draft.transactionId) },
            description = "Payment corrected: $reason",
        )
        purchase.expense_id?.let {
            audit(EntityType.EXPENSE, it, AuditAction.UPDATED, description = "Payment corrected from ${MoneyFormatter.format(current, purchase.currency)} to ${MoneyFormatter.format(draft.correctedAmountMinor, purchase.currency)}")
        }
        draft.transactionId
    }

    /** Assigns a monetary share to each category. Shares must equal the purchase amount. */
    fun splitCategories(purchaseId: String, shares: List<Pair<String, Long>>): Unit = write {
        val purchase = purchase(purchaseId)
        if (shares.isEmpty()) fail("Choose at least one category")
        if (shares.map { it.first }.toSet().size != shares.size) fail("Each category can appear once")
        if (shares.any { it.second <= 0 }) fail("Each share must be above zero")
        val sum = shares.sumOf { it.second }
        if (sum != purchase.amount_minor) {
            fail("Shares total ${MoneyFormatter.format(sum, purchase.currency)}; they must equal ${MoneyFormatter.format(purchase.amount_minor, purchase.currency)}")
        }
        shares.forEach { catalog.categoryById(it.first).executeAsOneOrNull() ?: fail("A category no longer exists") }
        val ts = now()
        val previous = allocationsJson(purchaseId)
        writeAllocations(purchaseId, purchase.currency, shares.sortedBy { it.first }, ts)
        ledger.deleteTransactionCategories(purchaseId)
        shares.forEach { ledger.insertTransactionCategory(purchaseId, it.first) }
        purchase.expense_id?.let { expenseId ->
            expenses.deleteExpenseCategories(expenseId)
            shares.forEach { expenses.insertExpenseCategory(expenseId, it.first) }
        }
        reallocateDependents(purchaseId, ts)
        audit(EntityType.TRANSACTION, purchaseId, AuditAction.UPDATED, previous = previous, new = allocationsJson(purchaseId), description = "Categories split")
    }

    // ---------------------------------------------------------------------------------------------
    // Transfers, repayments and standalone events

    fun transfer(draft: TransferDraft): String = write {
        if (ledger.transactionById(draft.transactionId).executeAsOneOrNull() != null) return@write draft.transactionId
        if (draft.fromSourceId == draft.toSourceId) fail("Choose two different accounts")
        val from = usableSource(draft.fromSourceId)
        val to = usableSource(draft.toSourceId)
        validateAmount(draft.sentAmountMinor)
        validateAmount(draft.receivedAmountMinor)
        validatePosting(draft.posting)
        if (from.currency == to.currency && draft.sentAmountMinor != draft.receivedAmountMinor) {
            fail("Both sides of a same-currency transfer must match. Record any fee separately.")
        }
        val methodId = resolveMethod(from, draft.methodId)
        val ts = now()
        insertEvent(
            draft.transactionId, TransactionType.TRANSFER, draft.sentAmountMinor, from.currency, draft.posting, null,
            draft.description?.trim()?.ifEmpty { null } ?: "Transfer to ${to.name}", null, ts,
        )
        ledger.insertEntry(draft.debitEntryId, draft.transactionId, from.id, EntryDirection.DEBIT.name, draft.sentAmountMinor, from.currency, methodId, ts, ts)
        ledger.insertEntry(draft.creditEntryId, draft.transactionId, to.id, EntryDirection.CREDIT.name, draft.receivedAmountMinor, to.currency, null, ts, ts)
        if (from.currency != to.currency) {
            ledger.insertConversion(
                draft.transactionId, draft.sentAmountMinor, from.currency, draft.receivedAmountMinor, to.currency,
                exchangeRate(draft.sentAmountMinor, from.currency, draft.receivedAmountMinor, to.currency),
                Iso.instant(draft.posting.postedInstant ?: draft.posting.transactionInstant), "Transfer",
            )
        }
        validateTransfer(draft.transactionId)
        audit(EntityType.TRANSACTION, draft.transactionId, AuditAction.CREATED, new = eventJson(draft.transactionId), description = postingLabel(draft.posting))
        draft.fee?.let { fee ->
            validateAmount(fee.amountMinor)
            insertEvent(fee.transactionId, fee.type, fee.amountMinor, from.currency, draft.posting, null, "${fee.type.label} for transfer", null, ts)
            ledger.insertEntry(fee.entryId, fee.transactionId, from.id, EntryDirection.DEBIT.name, fee.amountMinor, from.currency, methodId, ts, ts)
            addPendingValuations(fee.transactionId, from.currency, setOf(from.currency))
            insertLink(fee.linkId, fee.transactionId, draft.transactionId, RelationshipType.FEE_FOR, null, ts)
            audit(EntityType.TRANSACTION, fee.transactionId, AuditAction.CREATED, new = eventJson(fee.transactionId), description = postingLabel(draft.posting))
        }
        draft.transactionId
    }

    /** A bank payment against a card liability: debits the bank and credits the card once. Adds no spending. */
    fun payCreditCard(draft: CardPaymentDraft): String = write {
        if (ledger.transactionById(draft.transactionId).executeAsOneOrNull() != null) return@write draft.transactionId
        val bank = usableSource(draft.bankSourceId)
        val card = usableSource(draft.cardSourceId)
        if (card.balance_kind != "LIABILITY") fail("Choose a credit card to pay")
        if (bank.balance_kind != "ASSET") fail("Pay from an account that holds funds")
        if (bank.currency != card.currency) fail("The bank account and card must use the same currency")
        validateAmount(draft.amountMinor)
        validatePosting(draft.posting)
        val methodId = resolveMethod(bank, draft.methodId)
        val ts = now()
        insertEvent(
            draft.transactionId, TransactionType.PAYMENT, draft.amountMinor, bank.currency, draft.posting, null,
            draft.description?.trim()?.ifEmpty { null } ?: "Payment to ${card.name}", null, ts,
        )
        ledger.insertEntry(draft.bankEntryId, draft.transactionId, bank.id, EntryDirection.DEBIT.name, draft.amountMinor, bank.currency, methodId, ts, ts)
        ledger.insertEntry(draft.cardEntryId, draft.transactionId, card.id, EntryDirection.CREDIT.name, draft.amountMinor, card.currency, null, ts, ts)
        audit(EntityType.TRANSACTION, draft.transactionId, AuditAction.CREATED, new = eventJson(draft.transactionId), description = postingLabel(draft.posting))
        draft.transactionId
    }

    fun recordStandalone(draft: StandaloneDraft): String = write {
        if (ledger.transactionById(draft.transactionId).executeAsOneOrNull() != null) return@write draft.transactionId
        if (draft.type in setOf(TransactionType.PURCHASE, TransactionType.TRANSFER, TransactionType.PAYMENT, TransactionType.CASHBACK, TransactionType.REVERSAL, TransactionType.REFUND)) {
            fail("Use the dedicated screen for a ${draft.type.label.lowercase()}")
        }
        validateAmount(draft.amountMinor)
        validatePosting(draft.posting)
        val source = usableSource(draft.sourceId)
        val methodId = draft.methodId?.let { resolveMethod(source, it) }
            ?: if (source.type == PaymentSourceType.BANK_ACCOUNT.name && draft.direction == EntryDirection.DEBIT) resolveMethod(source, null) else null
        val ts = now()
        insertEvent(draft.transactionId, draft.type, draft.amountMinor, source.currency, draft.posting, null, draft.description?.trim()?.ifEmpty { null } ?: draft.type.label, null, ts, draft.notes)
        ledger.insertEntry(draft.entryId, draft.transactionId, source.id, draft.direction.name, draft.amountMinor, source.currency, methodId, ts, ts)
        draft.categoryId?.let {
            catalog.categoryById(it).executeAsOneOrNull() ?: fail("That category no longer exists")
            ledger.insertTransactionCategory(draft.transactionId, it)
            writeAllocations(draft.transactionId, source.currency, listOf(it to draft.amountMinor), ts)
        }
        if (draft.type in SPENDING_TYPES) addPendingValuations(draft.transactionId, source.currency, setOf(source.currency))
        audit(EntityType.TRANSACTION, draft.transactionId, AuditAction.CREATED, new = eventJson(draft.transactionId), description = postingLabel(draft.posting))
        draft.transactionId
    }

    /** Posts a pending event. Its entries start affecting balances and spending from the posting date. */
    fun markPosted(transactionId: String, postedInstant: Instant): Unit = write {
        val event = event(transactionId)
        if (event.status == TransactionStatus.POSTED.name) return@write
        if (event.status != TransactionStatus.PENDING.name) fail("Only a pending transaction can be posted")
        if (ledger.entriesForTransaction(transactionId).executeAsList().isEmpty()) fail("A posted event needs its account entries")
        val ts = now()
        ledger.setTransactionStatus(TransactionStatus.POSTED.name, Iso.instant(postedInstant), ts, transactionId)
        if (event.type == TransactionType.TRANSFER.name) validateTransfer(transactionId)
        audit(
            EntityType.TRANSACTION, transactionId, AuditAction.UPDATED,
            previous = buildJsonObject { put("status", event.status) },
            new = buildJsonObject { put("status", TransactionStatus.POSTED.name); put("postedDate", Iso.instant(postedInstant)) },
            description = "Posted",
        )
        event.expense_id?.let { expenseId ->
            val expense = expenses.expenseById(expenseId).executeAsOneOrNull()
            if (expense?.status == ExpenseStatus.ACTIVE.name) {
                expenses.updateExpense(
                    expense.title, expense.date, expense.platform_id, expense.frequency, expense.predictability, expense.necessity,
                    expense.description, ExpenseStatus.COMPLETED.name, expense.is_subscription, ts, expense.id,
                )
            }
        }
    }

    fun cancelPending(transactionId: String, failed: Boolean = false): Unit = write {
        val event = event(transactionId)
        if (event.status != TransactionStatus.PENDING.name) fail("Only a pending transaction can be cancelled")
        val status = if (failed) TransactionStatus.FAILED else TransactionStatus.CANCELLED
        ledger.setTransactionStatus(status.name, null, now(), transactionId)
        audit(
            EntityType.TRANSACTION, transactionId, AuditAction.UPDATED,
            previous = buildJsonObject { put("status", event.status) }, new = buildJsonObject { put("status", status.name) },
            description = status.label,
        )
        if (event.type == TransactionType.REVERSAL.name || event.type == TransactionType.CASHBACK.name) {
            cashbackRoot(transactionId)?.let { reallocateCashback(it, now()) }
        }
    }

    fun updateEventText(transactionId: String, description: String?, notes: String?, externalId: String?): Unit = write {
        val event = event(transactionId)
        ledger.updateTransactionText(description?.trim()?.ifEmpty { null }, notes?.trim()?.ifEmpty { null }, externalId?.trim()?.ifEmpty { null }, now(), transactionId)
        audit(
            EntityType.TRANSACTION, transactionId, AuditAction.UPDATED,
            previous = buildJsonObject { put("description", event.description); put("notes", event.notes) },
            new = buildJsonObject { put("description", description); put("notes", notes) },
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Relationships

    fun link(draft: LinkDraft): Unit = write {
        if (draft.type == RelationshipType.CASHBACK_FOR) {
            val cashback = event(draft.sourceId)
            if (cashback.type != TransactionType.CASHBACK.name) fail("Cashback must link to a purchase")
        }
        if (draft.sourceId == draft.targetId) fail("A transaction cannot be linked to itself")
        event(draft.sourceId)
        event(draft.targetId)
        val existing = ledger.relationshipsFrom(draft.sourceId).executeAsList()
        if (existing.any { it.target_transaction_id == draft.targetId && it.type == draft.type.name }) fail("These transactions are already linked this way")
        if (draft.type == RelationshipType.CASHBACK_FOR && existing.any { it.type == RelationshipType.CASHBACK_FOR.name }) {
            fail("This cashback is already linked to a purchase. Relink it from Link cashback.")
        }
        if (draft.type == RelationshipType.REVERSAL_OF && existing.any { it.type == RelationshipType.REVERSAL_OF.name }) {
            fail("A reversal can reverse only one transaction")
        }
        val ts = now()
        insertLink(draft.linkId, draft.sourceId, draft.targetId, draft.type, draft.description, ts)
        cashbackRoot(draft.sourceId)?.let { reallocateCashback(it, ts) }
    }

    fun unlink(linkId: String): Unit = write {
        val link = ledger.relationshipById(linkId).executeAsOneOrNull() ?: return@write
        val ts = now()
        removeLink(linkId, "Link removed")
        cashbackRoot(link.source_transaction_id)?.let { reallocateCashback(it, ts) }
    }

    // ---------------------------------------------------------------------------------------------
    // Valuations

    /** Saves the reporting-currency equivalent of a posted event. Creates no account movement. */
    fun saveEquivalent(transactionId: String, currency: String, equivalentMinor: Long): Unit = write {
        val event = event(transactionId)
        validateCurrency(currency)
        if (event.currency == currency) fail("This transaction is already in $currency")
        if (equivalentMinor < 0 || equivalentMinor > MAX_SAFE_MINOR) fail("Enter a valid amount")
        val previous = ledger.valuationFor(transactionId, currency).executeAsOneOrNull()
        ledger.saveValuation(transactionId, currency, equivalentMinor)
        audit(
            EntityType.TRANSACTION, transactionId, AuditAction.UPDATED,
            previous = buildJsonObject { put("valuationStatus", previous?.status ?: "PENDING"); put("equivalentMinor", previous?.equivalent_minor) },
            new = buildJsonObject { put("valuationStatus", "SAVED"); put("equivalentMinor", equivalentMinor); put("currency", currency) },
            description = "Saved $currency equivalent ${MoneyFormatter.format(equivalentMinor, currency)}",
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Internals

    internal fun <T> write(block: () -> T): T = db.transactionWithResult { block() }

    /** Runs several writer calls in one transaction: all of them commit, or none do. */
    fun <T> atomically(block: LedgerWriter.() -> T): T = write { block() }

    internal fun now(): String = Iso.instant(clock.now())

    internal fun fail(message: String): Nothing = throw LedgerError(message)

    internal fun audit(
        entityType: String,
        entityId: String,
        action: AuditAction,
        previous: JsonElement? = null,
        new: JsonElement? = null,
        description: String? = null,
    ) {
        val ts = now()
        library.insertAudit(ids.next(), entityType, entityId, action.name, previous?.toString(), new?.toString(), description, ts, ts)
    }

    internal fun validateAmount(amount: Long) {
        if (amount <= 0) fail("Enter an amount above zero")
        if (amount > MAX_SAFE_MINOR) fail("Amount is too large")
    }

    private fun validateCurrency(code: String) {
        if (!Currencies.isValidCode(code)) fail("Use a three-letter currency code")
    }

    private fun validatePosting(posting: Posting) {
        when (posting.status) {
            TransactionStatus.POSTED -> if (posting.postedInstant == null) fail("A posted event needs its posting date")
            TransactionStatus.PENDING -> if (posting.postedInstant != null) fail("A pending event has no posting date yet")
            else -> fail("New events are either pending or posted")
        }
    }

    private fun postingLabel(posting: Posting) = if (posting.status == TransactionStatus.POSTED) "Posted" else "Pending"

    internal fun usableSource(id: String): Payment_source {
        val source = accounts.sourceById(id).executeAsOneOrNull() ?: fail("Choose an account")
        if (source.archived_at != null) fail("${source.name} is archived")
        if (source.status == PaymentSourceStatus.CLOSED.name) fail("${source.name} is closed")
        return source
    }

    /** Bank-funded payments must identify the payment method; UNKNOWN is used when it is not known. */
    private fun resolveMethod(source: Payment_source, methodId: String?): String? {
        if (methodId != null) {
            val method = accounts.methodById(methodId).executeAsOneOrNull() ?: fail("That payment method no longer exists")
            if (method.archived_at != null) fail("${method.name} is archived")
            return methodId
        }
        return if (source.type == PaymentSourceType.BANK_ACCOUNT.name) LedgerSeed.UNKNOWN_METHOD_ID else null
    }

    private fun event(id: String): Financial_transaction = ledger.transactionById(id).executeAsOneOrNull() ?: fail("That transaction no longer exists")

    private fun purchase(id: String): Financial_transaction {
        val purchase = event(id)
        if (purchase.type != TransactionType.PURCHASE.name) fail("Choose a purchase")
        return purchase
    }

    internal fun insertEvent(
        id: String,
        type: TransactionType,
        amount: Long,
        currency: String,
        posting: Posting,
        expenseId: String?,
        description: String?,
        externalId: String?,
        ts: String,
        notes: String? = null,
    ) {
        ledger.insertTransaction(
            id = id, externalId = externalId, type = type.name, status = posting.status.name, amount = amount, currency = currency,
            transactionDate = Iso.instant(posting.transactionInstant), postedDate = posting.postedInstant?.let(Iso::instant),
            expenseId = expenseId, description = description, notes = notes, createdAt = ts, updatedAt = ts,
        )
    }

    private fun insertLink(id: String, sourceId: String, targetId: String, type: RelationshipType, description: String?, ts: String) {
        if (sourceId == targetId) fail("A transaction cannot be linked to itself")
        if (type.acyclic && reaches(targetId, sourceId)) fail("That link would create a loop")
        ledger.insertRelationship(id, sourceId, targetId, type.name, description, ts, ts)
        val new = buildJsonObject {
            put("linkId", id); put("type", type.name); put("source", sourceId); put("target", targetId)
        }
        audit(EntityType.TRANSACTION, sourceId, AuditAction.RELATIONSHIP_CREATED, new = new, description = "${type.label} linked")
        audit(EntityType.TRANSACTION, targetId, AuditAction.RELATIONSHIP_CREATED, new = new, description = "${type.label} linked")
    }

    private fun removeLink(linkId: String, description: String) {
        val link = ledger.relationshipById(linkId).executeAsOneOrNull() ?: return
        ledger.deleteRelationship(linkId)
        val previous = buildJsonObject {
            put("linkId", link.id); put("type", link.type); put("source", link.source_transaction_id); put("target", link.target_transaction_id)
        }
        audit(EntityType.TRANSACTION, link.source_transaction_id, AuditAction.RELATIONSHIP_REMOVED, previous = previous, description = description)
        audit(EntityType.TRANSACTION, link.target_transaction_id, AuditAction.RELATIONSHIP_REMOVED, previous = previous, description = description)
    }

    /** True when [from] already reaches [to] through hierarchical (acyclic) links. */
    private fun reaches(from: String, to: String): Boolean {
        val acyclic = RelationshipType.entries.filter { it.acyclic }.map { it.name }.toSet()
        val seen = mutableSetOf(from)
        val queue = ArrayDeque(listOf(from))
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current == to) return true
            ledger.relationshipsFrom(current).executeAsList().filter { it.type in acyclic }.forEach {
                if (seen.add(it.target_transaction_id)) queue += it.target_transaction_id
            }
        }
        return false
    }

    /** Validates one debit and one credit on two distinct accounts, with the sending side matching the event amount. */
    private fun validateTransfer(transactionId: String) {
        val event = event(transactionId)
        val entries = ledger.entriesForTransaction(transactionId).executeAsList()
        val debit = entries.singleOrNull { it.direction == EntryDirection.DEBIT.name } ?: fail("A transfer needs exactly one debit")
        val credit = entries.singleOrNull { it.direction == EntryDirection.CREDIT.name } ?: fail("A transfer needs exactly one credit")
        if (entries.size != 2) fail("A transfer has exactly two entries")
        if (debit.payment_source_id == credit.payment_source_id) fail("Choose two different accounts")
        if (debit.amount_minor != event.amount_minor || debit.currency != event.currency) fail("The sending side must match the transfer amount")
    }

    private fun resolveAllocations(categoryIds: List<String>, explicit: List<Pair<String, Long>>?, amount: Long): List<Pair<String, Long>> {
        categoryIds.forEach { catalog.categoryById(it).executeAsOneOrNull() ?: fail("A category no longer exists") }
        if (explicit != null) {
            if (explicit.any { it.second < 0 }) fail("Shares cannot be negative")
            if (explicit.sumOf { it.second } != amount) fail("Category shares must equal the purchase amount")
            explicit.forEach { catalog.categoryById(it.first).executeAsOneOrNull() ?: fail("A category no longer exists") }
            return explicit.sortedBy { it.first }
        }
        return categoryIds.firstOrNull()?.let { listOf(it to amount) } ?: emptyList()
    }

    internal fun writeAllocations(transactionId: String, currency: String, shares: List<Pair<String, Long>>, ts: String) {
        ledger.deleteAllocationsFor(transactionId)
        shares.filter { it.second > 0 }.forEach { (categoryId, amount) ->
            ledger.insertAllocation(ids.next(), transactionId, categoryId, currency, amount, ts, ts)
        }
    }

    /** Divides [amount] using a purchase's category shares in [currency]. */
    private fun proportional(purchaseId: String, currency: String, amount: Long): List<Pair<String, Long>> {
        val base = ledger.allocationsFor(purchaseId).executeAsList().filter { it.currency == currency }.map { it.category_id to it.amount_minor }
        return if (base.isEmpty()) emptyList() else Allocation.largestRemainder(amount, base)
    }

    /** Recalculates the shares of a purchase's linked cashback (and reversals), refunds and corrections. */
    internal fun reallocateDependents(purchaseId: String, ts: String) {
        val purchase = event(purchaseId)
        ledger.relationshipsTo(purchaseId).executeAsList().forEach { link ->
            when (link.type) {
                RelationshipType.CASHBACK_FOR.name -> reallocateCashback(link.source_transaction_id, ts)
                RelationshipType.REFUND_OF.name, RelationshipType.ADJUSTMENT_OF.name -> {
                    val dependent = event(link.source_transaction_id)
                    if (dependent.currency == purchase.currency) {
                        writeAllocations(dependent.id, dependent.currency, proportional(purchaseId, purchase.currency, dependent.amount_minor), ts)
                    }
                }
            }
        }
    }

    /**
     * Allocates a cashback credit by its purchase's category proportions, then allocates each reversal against the
     * remaining credited shares in posting order. A reversal of everything that remains restores those exact shares.
     * An unlinked credit (and its reversals) carries no category allocation.
     */
    internal fun reallocateCashback(cashbackId: String, ts: String) {
        val cashback = event(cashbackId)
        val purchaseId = ledger.relationshipsFrom(cashbackId).executeAsList().firstOrNull { it.type == RelationshipType.CASHBACK_FOR.name }?.target_transaction_id
        val reversals = ledger.relationshipsTo(cashbackId).executeAsList()
            .filter { it.type == RelationshipType.REVERSAL_OF.name }
            .map { event(it.source_transaction_id) }
            .filter { it.status != TransactionStatus.CANCELLED.name && it.status != TransactionStatus.FAILED.name }
            .sortedWith(compareBy<Financial_transaction>({ it.posted_date ?: it.transaction_date }, { it.id }))
        val shares = purchaseId?.let { proportional(it, cashback.currency, cashback.amount_minor) }.orEmpty()
        writeAllocations(cashbackId, cashback.currency, shares, ts)
        var remaining = shares
        reversals.forEach { reversal ->
            val left = remaining.sumOf { it.second }
            val taken = when {
                remaining.isEmpty() || left == 0L -> emptyList()
                reversal.amount_minor >= left -> remaining
                else -> Allocation.largestRemainder(reversal.amount_minor, remaining)
            }
            writeAllocations(reversal.id, reversal.currency, taken, ts)
            val takenBy = taken.toMap()
            remaining = remaining.map { (category, amount) -> category to (amount - (takenBy[category] ?: 0L)) }
        }
    }

    /** The cashback whose shares depend on [transactionId]: the cashback itself, or the cashback a reversal reverses. */
    private fun cashbackRoot(transactionId: String): String? {
        val event = ledger.transactionById(transactionId).executeAsOneOrNull() ?: return null
        return when (event.type) {
            TransactionType.CASHBACK.name -> event.id
            TransactionType.REVERSAL.name -> ledger.relationshipsFrom(event.id).executeAsList()
                .firstOrNull { it.type == RelationshipType.REVERSAL_OF.name }?.target_transaction_id
                ?.takeIf { ledger.transactionById(it).executeAsOneOrNull()?.type == TransactionType.CASHBACK.name }
            else -> null
        }
    }

    private fun reversedAmount(cashbackId: String): Long = ledger.relationshipsTo(cashbackId).executeAsList()
        .filter { it.type == RelationshipType.REVERSAL_OF.name }
        .map { event(it.source_transaction_id) }
        .filter { it.status != TransactionStatus.CANCELLED.name && it.status != TransactionStatus.FAILED.name }
        .sumOf { it.amount_minor }

    private fun linkedTotal(purchaseId: String, type: RelationshipType): Long = ledger.relationshipsTo(purchaseId).executeAsList()
        .filter { it.type == type.name }
        .map { event(it.source_transaction_id) }
        .filter { it.status != TransactionStatus.CANCELLED.name && it.status != TransactionStatus.FAILED.name }
        .sumOf { it.amount_minor }

    /** Purchase amount after linked corrections (debits add, credits subtract). */
    private fun netPaid(purchase: Financial_transaction): Long {
        val corrections = ledger.relationshipsTo(purchase.id).executeAsList()
            .filter { it.type == RelationshipType.ADJUSTMENT_OF.name }
            .map { event(it.source_transaction_id) }
            .filter { it.status == TransactionStatus.POSTED.name }
        return purchase.amount_minor + corrections.sumOf { c ->
            val direction = ledger.entriesForTransaction(c.id).executeAsList().firstOrNull()?.direction
            if (direction == EntryDirection.DEBIT.name) c.amount_minor else -c.amount_minor
        }
    }

    /** Leaves a PENDING valuation for each reporting currency that neither the event nor its entries use. */
    private fun addPendingValuations(transactionId: String, eventCurrency: String, entryCurrencies: Set<String>) {
        val currencies = buildSet {
            add(reportingCurrency())
            db.planningQueries.allBudgets().executeAsList().filter { it.archived_at == null && it.is_active == 1L }.forEach { add(it.currency) }
        }
        currencies.filter { it != eventCurrency && it !in entryCurrencies }.forEach { ledger.insertValuationIfAbsent(transactionId, it) }
    }

    private fun exchangeRate(originalMinor: Long, originalCurrency: String, convertedMinor: Long, convertedCurrency: String): String {
        val original = java.math.BigDecimal.valueOf(originalMinor, Currencies.fractionDigits(originalCurrency))
        val converted = java.math.BigDecimal.valueOf(convertedMinor, Currencies.fractionDigits(convertedCurrency))
        return converted.divide(original, 6, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }

    private fun allocationsJson(transactionId: String): JsonArray = buildJsonArray {
        ledger.allocationsFor(transactionId).executeAsList().forEach { a ->
            add(buildJsonObject { put("categoryId", a.category_id); put("amountMinor", a.amount_minor); put("currency", a.currency) })
        }
    }

    internal fun eventJson(transactionId: String): JsonObject {
        val event = event(transactionId)
        val entries: List<Account_entry> = ledger.entriesForTransaction(transactionId).executeAsList()
        return buildJsonObject {
            put("type", event.type)
            put("status", event.status)
            put("amountMinor", event.amount_minor)
            put("currency", event.currency)
            put("transactionDate", event.transaction_date)
            put("postedDate", event.posted_date)
            put(
                "entries",
                JsonArray(
                    entries.map { e ->
                        JsonObject(
                            mapOf(
                                "sourceId" to JsonPrimitive(e.payment_source_id),
                                "direction" to JsonPrimitive(e.direction),
                                "amountMinor" to JsonPrimitive(e.amount_minor),
                                "currency" to JsonPrimitive(e.currency),
                                "methodId" to JsonPrimitive(e.payment_method_id),
                            ),
                        )
                    },
                ),
            )
        }
    }
}
