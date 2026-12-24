package com.gajjartejas.expenses

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.compose.ui.test.onAllNodesWithContentDescription
import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.navigation.AttachmentsRoute
import com.gajjartejas.expenses.navigation.ExpensesRoute
import com.gajjartejas.expenses.navigation.ReceiptPreviewRoute
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Screens that need particular data: 06 (nothing matches) and 53 (a stored receipt). */
class SpecialStatesTest : LedgerUiTest() {
    @Test
    fun emptyRangeExplainsItselfAndOffersAWayBack() {
        launch()
        container.reporting.setRange(DateRange(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 1)))
        go(ExpensesRoute)
        assertShown("No matching activity")
        assertShown("Adjust dates")
        shot("dark-06-no-matching")
    }

    @Test
    fun receiptsAreStoredWithAChecksumAndPreviewed() {
        launch()
        val cache = container.appContext.cacheDir
        val owner = AttachmentOwner(AttachmentOwner.Kind.EXPENSE, ExampleLedger.AMAZON_EXPENSE)
        val image = File(cache, "receipt.png").apply {
            val b = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
            draw(Canvas(b)); outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val pdf = File(cache, "invoice.pdf").apply {
            val doc = PdfDocument()
            val page = doc.startPage(PdfDocument.PageInfo.Builder(600, 800, 1).create())
            draw(page.canvas); doc.finishPage(page); outputStream().use(doc::writeTo); doc.close()
        }
        val (imageId, pdfId) = runBlocking {
            listOf(image, pdf).map { source ->
                val draft = container.files.import(Uri.fromFile(source))
                assertEquals(source.length(), draft.sizeBytes)
                assertEquals(64, draft.checksum!!.length)
                assertTrue(container.files.file(draft.localPath).readBytes().contentEquals(source.readBytes()))
                container.ledger.records { attach(owner, draft) }.getOrThrow()
                draft.id
            }
        }
        rule.waitUntil(8_000) { container.engine.value!!.snapshot.attachmentById.keys.containsAll(listOf(imageId, pdfId)) }
        val stored = container.engine.value!!.snapshot.attachmentById
        assertEquals(AttachmentType.IMAGE, stored.getValue(imageId).type)
        assertEquals(AttachmentType.PDF, stored.getValue(pdfId).type)
        go(AttachmentsRoute("EXPENSE", ExampleLedger.AMAZON_EXPENSE)); shot("dark-52-attachments-filled")
        go(ReceiptPreviewRoute(imageId)); waitText("receipt.png"); shot("dark-53-receipt-image"); assertShown("₹1,398")
        go(ReceiptPreviewRoute(pdfId)); waitText("invoice.pdf")
        rule.waitUntil(8_000) { rule.onAllNodesWithContentDescription("First page of invoice.pdf").fetchSemanticsNodes().isNotEmpty() }
        shot("dark-53-receipt-pdf")
        assertShown("₹1,398")
    }

    private fun draw(canvas: Canvas) {
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.BLACK; textSize = 40f; isAntiAlias = true }
        listOf("Amazon", "Wireless mouse  799", "Keyboard  599", "Total  1,398").forEachIndexed { i, line -> canvas.drawText(line, 60f, 120f + i * 90f, paint) }
    }
}
