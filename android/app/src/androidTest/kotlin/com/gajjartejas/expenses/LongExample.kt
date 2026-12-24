package com.gajjartejas.expenses

import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.core.model.ExpenseStatus
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.ledger.BudgetDraft
import com.gajjartejas.expenses.ledger.CategoryDraft
import com.gajjartejas.expenses.ledger.ExpenseEdit
import com.gajjartejas.expenses.ledger.ItemDraft
import com.gajjartejas.expenses.ledger.LedgerSeed
import com.gajjartejas.expenses.ledger.MethodDraft
import com.gajjartejas.expenses.ledger.PlatformDraft
import com.gajjartejas.expenses.ledger.Posting
import com.gajjartejas.expenses.ledger.PurchaseDraft
import com.gajjartejas.expenses.ledger.SourceDraft
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.runBlocking

/** Renames the example records to long, realistic names and adds very large amounts. */
internal object LongExample {
    private val sources = mapOf(
        "ICICI Amazon Pay" to "HDFC Regalia Gold International", "HDFC Savings" to "State Bank of India Salary Account",
        "Amazon Pay balance" to "Paytm Payments Bank Wallet", "Wise USD" to "Wise Business Multi-currency USD",
    )
    private val categories = mapOf(
        "Shopping" to "Household shopping and supplies", "Electronics" to "Electronics and accessories",
        "Health" to "Health, medicines and insurance", "Restaurants" to "Restaurants and food delivery",
    )

    fun apply(container: AppContainer) = runBlocking {
        val before = container.engine.value!!.snapshot
        container.ledger.write {
            before.sources.forEach { s ->
                records.saveSource(
                    SourceDraft(s.id, sources[s.name] ?: s.name, s.type, s.currency, s.openingBalanceMinor, "The Hongkong and Shanghai Banking Corporation", s.maskedNumber, s.creditLimitMinor, s.billDay, s.dueDay),
                )
            }
            before.methods.filter { it.type != PaymentMethodType.UNKNOWN }.forEach { records.saveMethod(MethodDraft(it.id, "${it.name} for household bills", it.type)) }
            before.categories.forEach { c ->
                categories[c.name]?.let { records.saveCategory(CategoryDraft(c.id, it, CategoryType.EXPENSE, c.parentId, c.icon)) }
            }
            before.platforms.forEach { records.savePlatform(PlatformDraft(it.id, "${it.name} Seller Services Private Limited", it.website, "A long description that says what this merchant sells and where")) }
            before.items.forEach { i ->
                records.saveItem(ItemDraft(i.id, "Logitech MX Master 3S performance ${i.name.lowercase()}", "Logitech International S.A.", i.category, i.catalogCategoryIds, i.classification))
            }
            before.expenses.forEach { e ->
                records.editExpense(
                    ExpenseEdit(e.id, "${e.title}: annual maintenance contract renewal", e.date, e.platformId, null, e.categoryIds, e.classification, e.isSubscription, "Paid at the counter, warranty card is in the blue folder", ExpenseStatus.COMPLETED),
                )
            }
            before.budgets.forEach { b ->
                records.saveBudget(BudgetDraft(b.id, "Household shopping and supplies for the family", 2_500_000_000, b.currency, b.categoryId, b.timeZone, b.period, b.startDate, b.endDate))
            }
            val card = before.sources.first { it.name == "ICICI Amazon Pay" }
            postPurchase(
                PurchaseDraft(
                    expenseId = UUID.randomUUID().toString(), transactionId = UUID.randomUUID().toString(), entryId = UUID.randomUUID().toString(),
                    title = "Apartment down payment to the builder", date = LocalDate.of(2026, 10, 20), amountMinor = 12_345_678_950, currency = "INR",
                    posting = Posting.posted(Instant.parse("2026-10-20T08:00:00Z")), sourceId = card.id, categoryIds = listOf(LedgerSeed.SHOPPING),
                ),
            )
        }.getOrThrow()
        check(container.engine.value!!.snapshot.expenseById.containsKey(ExampleLedger.AMAZON_EXPENSE))
    }
}
