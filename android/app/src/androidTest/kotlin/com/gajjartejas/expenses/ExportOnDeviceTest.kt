package com.gajjartejas.expenses

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.gajjartejas.expenses.core.db.LedgerDatabaseOpener
import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.data.export.BackupReport
import com.gajjartejas.expenses.data.export.ExportState
import com.gajjartejas.expenses.data.export.LedgerRestore
import com.gajjartejas.expenses.navigation.ExportRoute
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exports and restores with Android's own SQLite, ZIP and picture code. The last step, starting the app again, needs a person. */
class ExportOnDeviceTest : LedgerUiTest() {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder get() = File(context.cacheDir, "export-test").apply { mkdirs() }

    private fun finish(): ExportState {
        rule.waitUntil(60_000) { container.exports.state.value !is ExportState.Working }
        return container.exports.state.value
    }

    private fun export(period: DateRange?): File {
        val zip = File(folder, "export.zip")
        container.exports.export(Uri.fromFile(zip), period, true)
        val state = finish()
        assertTrue("$state", state is ExportState.Finished)
        return zip
    }

    private fun entries(zip: File): Map<String, ByteArray> = ZipInputStream(zip.inputStream()).use { input ->
        generateSequence { input.nextEntry }.associate { it.name to input.readBytes() }
    }

    /** Every row of every table, as text. */
    private fun rows(database: File): Map<String, List<String>> = SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
        fun texts(sql: String) = db.rawQuery(sql, null).use { c -> buildList { while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { i -> "${c.getString(i)}" }) } }
        texts("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('sync_state', 'android_metadata') ORDER BY name")
            .associateWith { texts("SELECT * FROM $it").sorted() }
    }

    @Test
    fun anExportCanBeRestoredOnThisPhone() {
        launch()
        val picture = File(folder, "Receipt ₹.jpg").also { file ->
            file.outputStream().use { Bitmap.createBitmap(900, 700, Bitmap.Config.RGB_565).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        val draft = runBlocking { container.files.import(Uri.fromFile(picture)) }
        runBlocking { container.ledger.records { attach(AttachmentOwner(AttachmentOwner.Kind.EXPENSE, ExampleLedger.AMAZON_EXPENSE), draft) }.getOrThrow() }
        rule.waitUntil(10_000) { snapshot.attachmentById[draft.id] != null }

        val whole = export(null)
        val files = entries(whole)
        assertEquals("manifest.json", files.keys.first())
        assertTrue("${files.keys}", files.keys.any { it.startsWith("Documents/2026-10-22 Amazon order - Bill or receipt - Receipt ₹") })
        val month = entries(export(october))
        // Other tests may have paid with the example card in other months.
        assertTrue(month.getValue("Accounts.csv").decodeToString().contains("Amount owed,0.00,1398.00,5.00,1393.00"))
        assertFalse("November is not in it", month.values.any { "2026-11-" in it.decodeToString() })
        assertTrue("${month.keys}", month.keys.any { it.startsWith("Documents/") })

        // An export of a period is refused. One of everything waits for a yes, and can be left.
        container.exports.check(Uri.fromFile(File(folder, "export.zip")))
        assertTrue("${finish()}", (finish() as ExportState.Failed).message.contains("only 2026-10-01 to 2026-10-31"))
        val again = export(null)
        container.exports.check(Uri.fromFile(again))
        val ready = finish() as ExportState.ReadyToRestore
        assertEquals(snapshot.events.count { it.isLive } to snapshot.attachments.size, ready.preview.transactions to ready.preview.documents)
        go(ExportRoute)
        waitText("Replace your ledger?")
        rule.onNodeWithText("Cancel").performClick()
        rule.waitUntil(5_000) { container.exports.state.value == ExportState.Idle }

        // The exchange itself, in a place of its own.
        val place = File(folder, "phone")
        val database = File(place, "databases/ledger.db").apply { parentFile!!.mkdirs(); writeText("the previous one") }
        val stored = File(place, "files").apply { mkdirs() }
        fun restore() = LedgerRestore(File(place, "restore"), database, stored)
        again.inputStream().use { input -> restore().read(input, { LedgerDatabaseOpener.driver(context, it.path) }, container.files::makeThumbnail) { _, _ -> } }
        restore().accept()
        val outcome = restore().atStart { LedgerDatabaseOpener.openHelper(context, database.path).use { it.writableDatabase.query("SELECT 1").close() } }
        assertEquals(LedgerRestore.Outcome.RESTORED, outcome)
        restore().confirm()
        assertFalse(File(place, "restore").exists())
        val before = rows(context.getDatabasePath(LedgerDatabaseOpener.DATABASE_NAME)).mapValues { (table, rows) ->
            if (table == "sync_change") rows.map { it.substringBeforeLast('|') } else rows
        }
        val after = rows(database).mapValues { (table, rows) -> if (table == "sync_change") rows.map { it.substringBeforeLast('|') } else rows }
        assertEquals(before, after)
        assertTrue(File(stored, draft.localPath).readBytes().contentEquals(picture.readBytes()))
        assertTrue(File(stored, draft.thumbnailPath!!).length() > 0)

        runBlocking {
            container.ledger.records { detach(AttachmentOwner(AttachmentOwner.Kind.EXPENSE, ExampleLedger.AMAZON_EXPENSE), draft.id) }
            container.files.discard(listOf(draft))
        }
        folder.deleteRecursively()
    }

    @Test
    fun theScreenShowsWhatAnExportWillHold() {
        launch()
        go(ExportRoute)
        val all = snapshot.events.count { it.isLive }
        waitText("$all transactions")
        rule.onNodeWithText("Custom").performScrollTo().performClick()
        // The dates of the other screens are the first choice.
        waitText("October 2026")
        waitText("${container.engine.value!!.activity(october).size} transactions")
        waitText("An export of a period is for reading")
        rule.onNodeWithText("Include documents").performScrollTo().performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("0 documents", substring = true)).fetchSemanticsNodes().isEmpty() }
        container.exports.check(Uri.fromFile(File(folder, "nothing.zip")))
        waitText("The file could not be read or written")
        rule.onNodeWithText("Choose an export").performScrollTo()
        folder.deleteRecursively()
    }

    @Test
    fun theAutomaticBackupTellsHowItWentAndCanBeSwitchedOff() {
        launch()
        val backup = container.backup
        fun shows(report: BackupReport?, text: String) {
            backup.latest = report
            go(ExportRoute)
            waitText(text)
            rule.runOnUiThread { nav.popBackStack() }
        }
        try {
            val at = "2026-10-22T04:30:00.000Z"
            shows(null, "About once a day, to your Google account")
            shows(BackupReport(at, BackupReport.Result.SENT, 5_000_000, 3, 3), "with your ledger and 3 documents.")
            shows(BackupReport(at, BackupReport.Result.SENT, 5_000_000, 3, 9), "with your ledger and 3 of 9 documents.")
            shows(BackupReport(at, BackupReport.Result.SENT, 5_000, 0, 4), "with your ledger only. The documents do not fit")
            shows(BackupReport(at, BackupReport.Result.NOT_ENCRYPTED), "Set a screen lock on this phone.")
            shows(BackupReport(at, BackupReport.Result.TOO_LARGE), "Export your ledger instead.")
            go(ExportRoute)
            rule.onNodeWithText("Back up with Android").performScrollTo().performClick()
            waitText("Off. The next backup removes your ledger")
            assertFalse(backup.isOn)
            rule.onNodeWithText("Back up with Android").performClick()
            waitText("About once a day")
            assertTrue(backup.isOn)
        } finally {
            backup.latest = null
            backup.isOn = true
        }
    }

    /** Larger ledgers and files placed in the test app are used as they are, and the times reported. */
    @Test
    fun reportsHowLongItTakes() {
        rule.setContent { }
        rule.waitUntil(60_000) { container.engine.value != null }
        val report = StringBuilder("%d events, %d documents\n".format(snapshot.events.size, snapshot.attachments.size))
        fun <T> timed(what: String, block: () -> T): T {
            val start = SystemClock.elapsedRealtime()
            var most = 0L
            val watch = Thread { while (!Thread.interrupted()) { most = maxOf(most, Runtime.getRuntime().run { totalMemory() - freeMemory() }); try { Thread.sleep(20) } catch (_: InterruptedException) { break } } }.apply { start() }
            return block().also { watch.interrupt(); report.append("%-10s %6d ms, at most %d MB of memory\n".format(what, SystemClock.elapsedRealtime() - start, most shr 20)) }
        }
        val whole = timed("all") { export(null) }
        report.append("${whole.length() shr 20} MB\n")
        timed("check") { container.exports.check(Uri.fromFile(whole)); finish() }.let { assertTrue("$it", it is ExportState.ReadyToRestore) }
        container.exports.dismiss()
        val year = timed("a year") { export(DateRange(october.from.withMonth(1), october.from.withMonth(12).withDayOfMonth(31))) }
        report.append("${year.length() shr 10} KB\n")
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("report", report.toString()) })
        folder.deleteRecursively()
    }
}
