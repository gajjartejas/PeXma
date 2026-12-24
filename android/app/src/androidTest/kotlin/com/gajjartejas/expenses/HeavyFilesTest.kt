package com.gajjartejas.expenses

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.test.platform.app.InstrumentationRegistry
import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.ledger.DraftAttachment
import com.gajjartejas.expenses.navigation.ReceiptPreviewRoute
import com.gajjartejas.expenses.navigation.AttachmentsRoute
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Adds large and damaged files to an expense and opens each one. It makes its own; larger ones placed in the test app's
 * cache/heavy folder are used as well.
 */
class HeavyFilesTest : LedgerUiTest() {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder get() = File(context.cacheDir, "heavy").apply { mkdirs() }
    private val loading = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)

    private fun picture(name: String, width: Int, height: Int, orientation: Int = ExifInterface.ORIENTATION_NORMAL) = File(folder, name).also { file ->
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        Canvas(bitmap).run {
            drawColor(Color.WHITE)
            clipRect(0, 0, width, height / 8)
            drawColor(Color.RED) // A red band along the top of the stored picture.
        }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
        ExifInterface(file.path).run { setAttribute(ExifInterface.TAG_ORIENTATION, "$orientation"); saveAttributes() }
    }

    @Test
    fun largeAndDamagedFilesAreHandled() {
        picture("large.jpg", 8_000, 6_000)
        picture("sideways.jpg", 2_000, 1_500, ExifInterface.ORIENTATION_ROTATE_90)
        picture("cut off.jpg", 2_000, 1_500).run { writeBytes(readBytes().let { it.copyOf(it.size / 3) }) }
        File(folder, "not a picture.jpg").writeText("This is not a picture. ".repeat(50))
        File(folder, "empty.jpg").writeBytes(ByteArray(0))
        File(folder, "damaged.pdf").writeText("%PDF-1.4 and nothing else")
        File(folder, "long recording.mp4").outputStream().use { out -> repeat(60) { out.write(ByteArray(1 shl 20) { i -> (i * 31).toByte() }) } }

        launch()
        val report = StringBuilder()
        val drafts = folder.listFiles()!!.sortedBy { it.name }.map { file ->
            val before = Debug.getNativeHeapAllocatedSize()
            val start = SystemClock.elapsedRealtime()
            val draft = runBlocking { container.files.import(Uri.fromFile(file)) }
            report.append("%-20s %7.1f MB  added in %5d ms, memory kept %+d MB, thumbnail %s\n".format(
                file.name, file.length() / 1e6, SystemClock.elapsedRealtime() - start, (Debug.getNativeHeapAllocatedSize() - before) shr 20, draft.thumbnailPath != null,
            ))
            assertEquals(file.length(), draft.sizeBytes)
            assertEquals(file.length(), container.files.file(draft.localPath).length())
            runBlocking { container.ledger.records { attach(AttachmentOwner(AttachmentOwner.Kind.EXPENSE, ExampleLedger.AMAZON_EXPENSE), draft) }.getOrThrow() }
            draft
        }.associateBy { it.fileName }

        fun DraftAttachment.thumbnail() = BitmapFactory.decodeFile(container.files.file(thumbnailPath!!).path)
        drafts.getValue("sideways.jpg").thumbnail().run {
            assertTrue("The thumbnail stands upright", height > width)
            assertEquals("The band is on the right", Color.RED and 0xE00000, getPixel(width - 3, height / 2) and 0xE00000)
            assertTrue("and not on the left", Color.blue(getPixel(3, height / 2)) > 200)
        }
        assertNotNull(drafts.getValue("large.jpg").thumbnailPath)
        for (name in listOf("not a picture.jpg", "empty.jpg")) assertNull(name, drafts.getValue(name).thumbnailPath)

        rule.waitUntil(10_000) { drafts.values.all { snapshot.attachmentById[it.id] != null } }
        fun open(name: String, route: Any) {
            val start = SystemClock.elapsedRealtime()
            go(route)
            rule.waitUntil(30_000) { rule.onAllNodes(loading).fetchSemanticsNodes().isEmpty() }
            rule.waitForIdle()
            report.append("%-20s opened in %d ms\n".format(name, SystemClock.elapsedRealtime() - start))
        }
        open("the list", AttachmentsRoute("EXPENSE", ExampleLedger.AMAZON_EXPENSE))
        for ((name, draft) in drafts) {
            open(name, ReceiptPreviewRoute(draft.id))
            when (name) {
                "not a picture.jpg", "empty.jpg" -> waitText("This picture could not be opened")
                "damaged.pdf" -> waitText("This PDF could not be opened")
            }
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("report", report.toString()) })
        // Leave nothing behind for the tests that follow.
        runBlocking {
            drafts.values.forEach { container.ledger.records { detach(AttachmentOwner(AttachmentOwner.Kind.EXPENSE, ExampleLedger.AMAZON_EXPENSE), it.id) } }
            container.files.discard(drafts.values.toList())
        }
        folder.deleteRecursively()
    }
}
