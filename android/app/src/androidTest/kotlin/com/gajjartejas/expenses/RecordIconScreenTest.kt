package com.gajjartejas.expenses

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.gajjartejas.expenses.core.model.RecordIcon
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.ledger.IconDraft
import com.gajjartejas.expenses.ledger.PlatformDraft
import com.gajjartejas.expenses.navigation.EditCategoryRoute
import com.gajjartejas.expenses.navigation.EditMerchantRoute
import com.gajjartejas.expenses.navigation.EditMethodRoute
import com.gajjartejas.expenses.navigation.EditSourceRoute
import com.gajjartejas.expenses.navigation.HomeRoute
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Icons that people choose for their categories, merchants, accounts and payment methods. */
class RecordIconScreenTest : LedgerUiTest() {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val tag = System.nanoTime().toString().takeLast(6)

    private fun openIcons(words: String) {
        val form = nav.currentBackStackEntry!!.id
        click("Icon")
        await("the icons") { nav.currentBackStackEntry?.id != form }
        waitText("Choose an icon")
        rule.onAllNodes(hasText("Search icons or type an emoji") and hasSetTextAction()).onFirst().performTextReplacement(words)
        rule.waitForIdle()
    }

    @Test
    fun anIconOrEmojiIsChosenOnTheForm() {
        launch()
        go(EditCategoryRoute())
        fill("Name", "Tea $tag")
        openIcons("coffee")
        shot("dark-64-icons-found")
        tap(hasContentDescription("Coffee") and hasClickAction())
        waitText("Coffee")
        save("Save category")
        await("category") { snapshot.categories.any { it.name == "Tea $tag" && it.icon == RecordIcon("local_cafe") } }

        val method = snapshot.methods.first { it.name == "Google Pay UPI" }
        go(EditMethodRoute(method.id))
        openIcons("\uD83D\uDCB8")
        choose("Use this emoji")
        waitText("Emoji")
        save("Save changes")
        await("emoji") { snapshot.methodById.getValue(method.id).icon == RecordIcon("\uD83D\uDCB8") }

        // Taking it away brings back the usual one.
        go(EditMethodRoute(method.id))
        openIcons("")
        choose("Remove the icon")
        waitText("None chosen")
        save("Save changes")
        await("no icon") { snapshot.methodById.getValue(method.id).icon.isEmpty }

        // Editing something else keeps the icon.
        val tea = snapshot.categories.first { it.name == "Tea $tag" }
        go(EditCategoryRoute(tea.id))
        waitText("Coffee")
        fill("Name", "Chai $tag")
        save("Save category")
        await("renamed") { snapshot.categoryById.getValue(tea.id).run { name == "Chai $tag" && icon.name == "local_cafe" } }
    }

    private fun picture(name: String, width: Int, height: Int, orientation: Int = ExifInterface.ORIENTATION_NORMAL): Uri {
        val file = File(context.cacheDir, name)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).run {
            drawColor(Color.WHITE)
            clipRect(0, 0, width / 4, height)
            drawColor(Color.RED) // The left quarter.
        }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(file.path).run { setAttribute(ExifInterface.TAG_ORIENTATION, "$orientation"); saveAttributes() }
        return Uri.fromFile(file)
    }

    @Test
    fun aPictureBecomesASmallIcon() {
        launch()
        fun icon(uri: Uri) = runBlocking { container.files.importIcon(uri) }
        fun pixels(uri: Uri): Bitmap = icon(uri)!!.let { draft ->
            assertTrue("${draft.sizeBytes} bytes", draft.sizeBytes < 100_000)
            BitmapFactory.decodeFile(container.files.file(draft.localPath).path).also { runBlocking { container.files.discard(listOf(draft)) } }
        }
        pixels(picture("photo.jpg", 4_000, 3_000)).run {
            assertEquals(256 to 256, width to height)
            assertEquals("Filled to the corners", 255, Color.alpha(getPixel(255, 0)))
        }
        pixels(picture("word mark.jpg", 900, 200)).run {
            assertEquals(256 to 256, width to height)
            assertEquals("Space above", 0, Color.alpha(getPixel(128, 10)))
            assertTrue("The left end is there", Color.red(getPixel(4, 128)) > 200 && Color.blue(getPixel(4, 128)) < 80)
        }
        pixels(picture("turned.jpg", 800, 800, ExifInterface.ORIENTATION_ROTATE_90)).run {
            assertTrue("What was on the left is on top", Color.blue(getPixel(128, 10)) < 80 && Color.blue(getPixel(10, 200)) > 200)
        }
        assertEquals("A small one is not blown up", 48, pixels(picture("small.png", 48, 48)).width)
        assertNull(icon(Uri.fromFile(File(context.cacheDir, "text.jpg").apply { writeText("Not a picture") })))

        // It stands for the merchant's purchases, and stays when the account beside it changes.
        val amazon = snapshot.platforms.first { it.name == "Amazon" }
        val draft = icon(picture("logo.jpg", 500, 500))!!
        runBlocking { container.ledger.records { savePlatform(PlatformDraft(amazon.id, amazon.name, amazon.website, amazon.description, IconDraft(picture = draft))) }.getOrThrow() }
        await("logo") { snapshot.platformById.getValue(amazon.id).icon.attachmentId == draft.id }
        val purchase = snapshot.eventById.getValue(ExampleLedger.AMAZON_PURCHASE)
        assertEquals(draft.id, engine.row(purchase).icon?.attachmentId)
        go(HomeRoute)
        waitText("Amazon order")
        shot("dark-01-with-icons")
        go(EditMerchantRoute(amazon.id))
        waitText("Your picture")
        shot("dark-51-with-picture")
        go(EditSourceRoute(snapshot.sources.first { it.name == "HDFC Savings" }.id))
        waitText("None chosen")
        assertNotNull(snapshot.attachmentById[draft.id])
        runBlocking { container.ledger.records { savePlatform(PlatformDraft(amazon.id, amazon.name, amazon.website, amazon.description, IconDraft())) }.getOrThrow() }
    }
}
