package com.gajjartejas.expenses

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import com.gajjartejas.expenses.core.model.PaymentSourceType
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.navigation.AddExpenseGraph
import com.gajjartejas.expenses.navigation.EditCategoryRoute
import com.gajjartejas.expenses.navigation.EditExpenseRoute
import com.gajjartejas.expenses.navigation.PayCardRoute
import com.gajjartejas.expenses.navigation.RecordRefundRoute
import com.gajjartejas.expenses.navigation.TransferRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fields for a merchant, account, payment method or category open a screen to search, pick and add. */
class ChooseScreenTest : LedgerUiTest() {
    private val tag = System.nanoTime().toString().takeLast(6)

    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun everythingAnExpenseNeedsCanBeAddedOnTheWay() {
        launch()
        go(AddExpenseGraph())
        waitText("Step 1 of 3")
        fill("Amount paid", "250")
        addChoice("Merchant", "Bakery $tag", "Save merchant")
        await("the merchant") { fieldHolds("Bakery $tag") }
        assertTrue("What was typed before is still there", fieldHolds("250"))
        addChoice("Account", "Purse $tag", "Save source") { pick("Type", "Cash") }
        await("the account") { fieldHolds("Purse $tag · INR") }
        // The new category goes under a parent that is new as well.
        search("Spending category", "Cakes $tag")
        choose("Add “Cakes $tag”")
        waitText("Add category")
        addChoice("Parent category", "Treats $tag", "Save category")
        await("the parent") { fieldHolds("Treats $tag") }
        click("Save category")
        await("the category") { fieldHolds("Treats $tag › Cakes $tag") }
        shot("dark-10-chosen")
        click("Continue to items")
        click("Continue to review")
        click("Save expense")
        await("the expense") { snapshot.expenses.any { it.title == "Bakery $tag" } }
        val expense = snapshot.expenses.single { it.title == "Bakery $tag" }
        assertEquals("Bakery $tag", snapshot.platformById.getValue(expense.platformId!!).name)
        assertEquals("Treats $tag › Cakes $tag", snapshot.categoryPath(expense.categoryIds.single()))
        val account = snapshot.sources.single { it.name == "Purse $tag" }
        assertEquals(PaymentSourceType.CASH, account.type)
        assertEquals(-25_000L, snapshot.balanceOf(account.id))
    }

    @Test
    fun searchingLeavingAndClearingWork() {
        launch()
        go(EditExpenseRoute(ExampleLedger.AMAZON_EXPENSE))
        search("Merchant", "nothing like $tag")
        waitText("No merchants match")
        tap(hasContentDescription("Clear search"))
        waitText("Amazon")
        // Going back changes nothing.
        rule.runOnUiThread { nav.popBackStack() }
        await("the form") { fieldHolds("Amazon") }
        search("Merchant", "AMAZON.in")
        assertTrue("Found by its website, in any case", shown("Amazon"))
        fill("Search merchants", "net")
        val found = rule.onAllNodes(hasClickAction() and hasText("Net", substring = true) and !hasText("Search merchants")).fetchSemanticsNodes()
        assertEquals(listOf("Netflix"), found.map { it.config[SemanticsProperties.Text].first().text })
        fill("Search merchants", "")
        choose("No merchant")
        await("no merchant") { fieldHolds("No merchant") }

        // Several categories: one that is added here is ticked at once, and only Done brings them back.
        search("Categories", "Gadgets $tag")
        choose("Add “Gadgets $tag”")
        click("Save category")
        await("the list again") { nav.currentDestination?.route?.contains("ChooseRoute") == true }
        waitText("Gadgets $tag")
        click("Done")
        await("both categories") { rule.onAllNodes(hasText("Gadgets $tag", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        click("Save changes")
        await("saved") { snapshot.expenseById.getValue(ExampleLedger.AMAZON_EXPENSE).categoryIds.size == 2 }
        assertNull(snapshot.expenseById.getValue(ExampleLedger.AMAZON_EXPENSE).platformId)
        // Put the example back as the other tests expect it.
        go(EditExpenseRoute(ExampleLedger.AMAZON_EXPENSE))
        pick("Merchant", "Amazon")
        search("Categories", "Gadgets $tag")
        choose("Gadgets $tag")
        click("Done")
        save("Save changes")
        await("restored") { snapshot.expenseById.getValue(ExampleLedger.AMAZON_EXPENSE).run { categoryIds.size == 1 && platformId != null } }
    }

    @Test
    fun onlyChoicesThatFitAreOffered() {
        launch()
        go(TransferRoute())
        val from = snapshot.sources.first { !it.isLiability }
        search("To", "")
        waitText("Choose the receiving account")
        assertEquals("The sending account cannot receive", 0, rule.onAllNodes(hasText(from.name, substring = true) and hasClickAction()).fetchSemanticsNodes().size)
        rule.runOnUiThread { nav.popBackStack() }

        go(PayCardRoute())
        search("Card", "")
        assertTrue(shown("ICICI Amazon Pay"))
        assertTrue(!shown("HDFC Savings"))
        rule.runOnUiThread { nav.popBackStack() }

        // A refund of a rupee purchase takes no dollar account, not even a new one.
        go(RecordRefundRoute(ExampleLedger.AMAZON_PURCHASE))
        search("Receiving account", "")
        waitText("Only accounts in INR fit here")
        assertTrue(!shown("Wise USD"))
        fill("Search accounts", "Euros $tag")
        choose("Add “Euros $tag”")
        pick("Currency", "EUR")
        click("Save source")
        await("the new account") { snapshot.sources.any { it.name == "Euros $tag" } }
        await("the list again") { nav.currentDestination?.route?.contains("ChooseRoute") == true }
        waitText("No accounts match")

        // A category cannot go beneath itself or what is under it.
        go(EditCategoryRoute(snapshot.categories.first { it.name == "Shopping" }.id))
        search("Parent category", "")
        waitText("None · top level")
        rule.waitUntil(8_000) { shown("Food") }
        assertTrue(!shown("Electronics"))
    }
}
