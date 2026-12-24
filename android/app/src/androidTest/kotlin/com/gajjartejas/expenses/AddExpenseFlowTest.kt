package com.gajjartejas.expenses

import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.navigation.AddExpenseGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AddExpenseFlowTest : LedgerUiTest() {
    /** Screens 10 → 11 → 12 → 14 → 15 → 16, ending with one posted purchase. */
    @Test
    fun itemizedPurchaseIsSavedOnceAndShowsItsNetCost() {
        launch()
        val before = container.engine.value!!.snapshot
        val card = before.sources.single { it.name == "ICICI Amazon Pay" }
        val owed = before.balanceOf(card.id)
        val title = "USB hub ${System.nanoTime()}"

        go(AddExpenseGraph())
        waitText("Step 1 of 3")
        fill("Amount paid", "2500")
        fill("Title", title)
        click("Account", substring = true)
        click("ICICI Amazon Pay", substring = true)
        shot("10-add-expense")
        click("Continue to items")
        waitText("No items yet")
        click("Add item")
        waitText("Choose an item")
        shot("12-choose-an-item")
        fill("Search items", "mouse")
        assertAboveKeyboard("Create item")
        click("Create item")
        fill("Unit price", "2499")
        fill("Item name", title)
        shot("14-edit-item")
        click("Save item")
        waitText("Reconcile before saving")
        shot("11-expense-items")
        // A ₹1 difference must be reconciled before the purchase can be saved.
        click("Use items total", substring = true)
        waitText("Items reconcile")
        click("Continue to review")
        waitText("Confirm expense")
        shot("15-confirm-expense")
        click("Save expense")
        waitText("Net cost")
        shot("16-expense-details-new")

        rule.waitUntil(8_000) { container.engine.value!!.snapshot.expenses.any { it.title == title } }
        val after = container.engine.value!!.snapshot
        val expense = after.expenses.single { it.title == title }
        val purchase = after.eventsByExpense.getValue(expense.id).single()
        assertEquals(TransactionType.PURCHASE, purchase.type)
        assertEquals(249_900L, purchase.amountMinor)
        assertEquals(1, expense.lines.size)
        assertEquals(owed + 249_900L, after.balanceOf(card.id))
    }

    @Test
    fun leavingTheFlowSavesNothing() {
        launch()
        val before = container.engine.value!!.snapshot
        go(AddExpenseGraph())
        waitText("Step 1 of 3")
        fill("Amount paid", "999")
        fill("Title", "Abandoned")
        click("Continue to items")
        waitText("No items yet")
        rule.runOnUiThread { nav.popBackStack<AddExpenseGraph>(inclusive = true) }
        waitText("Net spending")
        val after = container.engine.value!!.snapshot
        assertEquals(before.events.size, after.events.size)
        assertTrue(after.expenses.none { it.title == "Abandoned" })
    }
}
