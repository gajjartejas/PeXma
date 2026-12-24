package com.gajjartejas.expenses

import com.gajjartejas.expenses.core.model.BudgetPeriod
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ItemCategoryType
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.RecurringExpenseStatus
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.time.LedgerDates
import com.gajjartejas.expenses.ledger.LedgerSeed
import com.gajjartejas.expenses.navigation.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Saves budgets, schedules and library records through their real forms. */
class PlanningFormsTest : LedgerUiTest() {
    private val tag = (System.nanoTime() % 1_000_000).toString()
    private val today get() = LedgerDates.localDate(container.clock.now(), container.settings.settings.value.zone)

    // 42 · Edit budget
    @Test
    fun aBudgetIsCreatedThenChanged() {
        launch()
        go(EditBudgetRoute())
        saveRefused("Save budget")
        fill("Budget name", "Fuel $tag")
        fill("Limit", "3000")
        pick("Category", "Transportation › Fuel")
        save("Save budget")
        await("budget") { snapshot.budgets.any { it.name == "Fuel $tag" } }
        val budget = snapshot.budgets.single { it.name == "Fuel $tag" }
        assertEquals(300_000L, budget.amountMinor)
        assertEquals(LedgerSeed.FUEL, budget.categoryId)
        assertEquals(BudgetPeriod.MONTHLY, budget.period)

        go(EditBudgetRoute(budget.id))
        fill("Limit", "3500.50")
        save("Save changes")
        await("new limit") { snapshot.budgets.single { it.id == budget.id }.amountMinor == 350_050L }
        assertEquals(1, snapshot.budgets.count { it.name == "Fuel $tag" })
    }

    // 47, 46, 10–15 · A schedule is an expectation until its payment posts, and then moves on exactly once.
    @Test
    fun aRecurringPaymentPostsOnceAndAdvancesTheSchedule() {
        launch()
        go(EditRecurringRoute())
        pick("Template", "New template")
        fill("Title", "Gym $tag")
        fill("Expected amount", "1200")
        pick("Frequency", "Monthly")
        pick("Funding account", "ICICI Amazon Pay")
        val before = engine.total(october.copy(to = today.plusYears(1))).netMinor
        save("Save schedule")
        await("schedule") { snapshot.recurring.any { snapshot.expenseById[it.expenseId]?.title == "Gym $tag" } }
        val schedule = snapshot.recurring.single { snapshot.expenseById[it.expenseId]?.title == "Gym $tag" }
        assertEquals(ExpenseFrequency.MONTHLY, schedule.frequency)
        assertEquals(RecurringExpenseStatus.ACTIVE, schedule.status)
        assertEquals("A schedule alone is not spending", before, engine.total(october.copy(to = today.plusYears(1))).netMinor)

        go(RecurringDetailsRoute(schedule.id))
        click("Record payment")
        waitText("Step 1 of 3")
        await("prefill") { fieldHolds("1200") }
        click("Continue to items")
        click("Continue to review")
        click("Save expense")
        await("payment") { snapshot.events.any { it.description == "Gym $tag" } }
        val payment = snapshot.events.single { it.description == "Gym $tag" }
        assertEquals(TransactionType.PURCHASE, payment.type)
        assertEquals(120_000L, payment.amountMinor)
        assertEquals(schedule.nextDueDate.plusMonths(1), snapshot.recurring.single { it.id == schedule.id }.nextDueDate)
    }

    // 49, 51, 28, 14 · Library records
    @Test
    fun libraryRecordsAreSaved() {
        launch()
        go(EditCategoryRoute(parentId = LedgerSeed.HEALTH))
        saveRefused("Save category")
        fill("Name", "Dental $tag")
        save("Save category")
        await("category") { snapshot.categories.any { it.name == "Dental $tag" && it.parentId == LedgerSeed.HEALTH } }

        go(EditMerchantRoute())
        fill("Name", "Clinic $tag")
        fill("Website", "https://clinic.example")
        save("Save merchant")
        await("merchant") { snapshot.platforms.any { it.name == "Clinic $tag" && it.website == "https://clinic.example" } }

        go(EditMethodRoute())
        fill("Display name", "PhonePe $tag")
        pick("Type", "UPI")
        save("Save method")
        await("method") { snapshot.methods.any { it.name == "PhonePe $tag" && it.type == PaymentMethodType.UPI } }

        go(EditCatalogItemRoute())
        fill("Item name", "Toothbrush $tag")
        click("Physical")
        pick("Catalog category", "Dental $tag")
        fill("Weight", "20")
        pick("Weight unit", "Gram")
        save("Save item")
        await("item") { snapshot.items.any { it.name == "Toothbrush $tag" } }
        val item = snapshot.items.single { it.name == "Toothbrush $tag" }
        assertEquals(ItemCategoryType.PHYSICAL, item.category)
        assertEquals(20.0, item.weight!!, 0.0)
        assertTrue(item.catalogCategoryIds.single() in snapshot.withDescendants(LedgerSeed.HEALTH))
    }
}
