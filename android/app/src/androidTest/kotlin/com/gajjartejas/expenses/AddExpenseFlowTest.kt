package com.gajjartejas.expenses

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.hasContentDescription
import androidx.test.platform.app.InstrumentationRegistry
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.navigation.AddExpenseGraph
import com.gajjartejas.expenses.navigation.AttachmentsRoute
import java.io.File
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

    /** The phone's file picker offers every file, so a warranty video or an e-mail can go with the purchase. */
    @Test
    fun anyKindOfFileCanBeAReceipt() {
        launch()
        val title = "Camera ${System.nanoTime()}"
        val video = File(rule.activity.cacheDir, "warranty.mp4").apply { writeBytes(ByteArray(3_000_000) { it.toByte() }) }
        val picker = FilePicker(video)
        val instrumentation = InstrumentationRegistry.getInstrumentation().apply { addMonitor(picker) }
        try {
            go(AddExpenseGraph())
            waitText("Step 1 of 3")
            fill("Amount paid", "500")
            fill("Title", title)
            click("Account", substring = true)
            click("ICICI Amazon Pay", substring = true)
            click("Continue to items")
            click("Continue to review")
            waitText("Confirm expense")
            click("Add receipt")
            waitText("What is this file?")
            click("Bill or receipt")
            assertShown("Bill or receipt · 2.9 MB")
            click("Save expense")
            waitText("Net cost")

            val expense = container.engine.value!!.snapshot.expenses.single { it.title == title }
            go(AttachmentsRoute("EXPENSE", expense.id))
            waitText("1 file")
            tap(hasContentDescription("Add attachment"))
            click("Any file")
            waitText("What is this file?")
            shot("52-what-is-this-file")
            click("Done") // The name says that it is a warranty.
            waitText("2 files")
            assertShown("Warranty · Other · 2.9 MB")
            assertEquals(listOf(listOf("*/*"), listOf("*/*")), picker.offered)
            val saved = container.engine.value!!.snapshot.attachments.filter { it.fileName == "warranty.mp4" }
            assertTrue(saved.isNotEmpty() && saved.all { container.files.file(it.localPath).readBytes().contentEquals(video.readBytes()) })
        } finally {
            instrumentation.removeMonitor(picker)
            video.delete()
        }
    }

    /** Answers in place of the phone's file picker, and notes which types it was asked to offer. */
    private class FilePicker(private val file: File) : Instrumentation.ActivityMonitor() {
        val offered = mutableListOf<List<String>>()

        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
            offered += intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES).orEmpty().toList()
            return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        }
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
