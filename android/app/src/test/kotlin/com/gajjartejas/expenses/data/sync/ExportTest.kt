package com.gajjartejas.expenses.data.sync

import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.db.LedgerMigrations
import com.gajjartejas.expenses.core.db.SqlScriptSplitter
import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.data.export.ExportError
import com.gajjartejas.expenses.data.export.ExportManifest
import com.gajjartejas.expenses.data.export.LedgerRestore
import com.gajjartejas.expenses.data.export.Spreadsheets
import com.gajjartejas.expenses.data.export.ExportContents
import com.gajjartejas.expenses.ledger.IST
import com.gajjartejas.expenses.ledger.balances
import com.gajjartejas.expenses.ledger.ist
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.sql.DriverManager
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exports made and restored on the phone. [ExportEndToEndTest] compares them with those of the web app. */
class ExportTest {
    private val october = DateRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31))

    private fun device(name: String): Device = Device().apply {
        val bank = fixture.bank(name)
        val bought = fixture.purchase(bank, 12_300, ist(2026, 9, 2), title = "$name in September", platform = "$name shop")
        fixture.purchase(bank, 4_500, ist(2026, 10, 2), title = "$name in October")
        attach(AttachmentOwner.Kind.EXPENSE, bought.expenseId, "$name.jpg", Random(1).nextBytes(400_000))
    }

    /** What is on a device: every record, and every document by name and content. */
    private fun Device.contents(): String = dump(fixture.driver) +
        files.walk().filter(File::isFile).map { "${it.relativeTo(files)} ${it.length()} ${it.readBytes().contentHashCode()}" }.sorted().joinToString("\n")

    @Test
    fun theReferencePurchaseAddsUp() {
        val device = Device()
        ExampleLedger.loadInto(device.fixture.writer)
        val engine = device.fixture.engine()
        val contents = ExportContents(engine.snapshot, october, IST)
        val sheets = Spreadsheets(engine, contents, emptyMap()).files.mapValues { (_, write) -> StringBuilder().also(write).lines() }
        assertTrue(sheets.getValue("Accounts.csv").any { it.endsWith("Amount owed,0.00,1398.00,5.00,1393.00") })
        val spending = sheets.getValue("Spending by category.csv").drop(1).filter(String::isNotEmpty).sumOf { it.substringAfterLast(',').toBigDecimal() }
        assertEquals("1393.00", spending.toPlainString())
        assertEquals(139_300, engine.total(october).netMinor)
    }

    @Test
    fun aRestoredLedgerIsTheSame() {
        val from = device("First")
        val zip = from.export(null)
        val to = device("Second")
        restore(to, zip)
        val restored = Device(to.folder)
        assertEquals(dump(from.fixture.driver), dump(restored.fixture.driver))
        assertEquals(from.fixture.snapshot().balances, restored.fixture.snapshot().balances)
        val record = restored.fixture.snapshot().attachments.single()
        assertTrue(File(restored.files, record.localPath).readBytes().contentEquals(File(from.files, record.localPath).readBytes()))
        assertEquals("Nothing of the previous ledger stays", 1, File(restored.files, "attachments").list()!!.size)
        assertFalse(File(to.folder, "work/restore").exists())
        // It has never synced, so everything would go to a new server, with the times at which it was changed.
        val driver = restored.fixture.driver
        assertEquals(listOf(listOf("applying", "0")), TestLedger.strings(driver, "SELECT key, value FROM sync_state", 2))
        assertEquals(0, TestLedger.scalarLong(driver, "SELECT count(*) FROM sync_change WHERE origin IS NOT NULL"))
        val times = "SELECT kind, record_id, changed_at FROM sync_change ORDER BY 1, 2"
        assertEquals(TestLedger.strings(from.fixture.driver, times, 3), TestLedger.strings(driver, times, 3))
    }

    @Test
    fun aPeriodHoldsNothingElse() {
        // The second device stands for a phone with an old Android, which cleans up in another way.
        for (sqlite in listOf(null, "3.18.2")) {
            val device = Device(sqlite = sqlite)
            val bank = device.fixture.bank()
            val old = device.fixture.purchase(bank, 12_300, ist(2026, 9, 2), title = "SEPTEMBER-SECRET", platform = "SECRET-SHOP")
            device.attach(AttachmentOwner.Kind.EXPENSE, old.expenseId, "SECRET.jpg", "SECRET-BYTES".toByteArray())
            device.fixture.purchase(bank, 4_500, ist(2026, 10, 2), title = "Tea")
            val zip = Unpacked(device.export(october))
            assertTrue(zip.raw.getValue(ExportManifest.DATABASE).decodeToString().contains("Tea"))
            for ((name, bytes) in zip.raw) assertFalse(name, "SECRET" in name || "SECRET" in bytes.decodeToString())
            assertEquals(emptyMap<String, String>(), zip.documents)
            assertEquals(50_000_000L - 12_300 - 4_500, TestLedger.scalarLong(openLedger(zip.database), "SELECT balance_minor FROM account_balance"))
        }
    }

    @Test
    fun aStoppedExportLeavesNothing() {
        val device = device("First")
        for (stopAt in listOf(0L, 300_000, 700_000)) {
            assertThrows(IllegalStateException::class.java) {
                device.exporter.write(ByteArrayOutputStream(), device.fixture::engine, null, true, Instant.now()) { done, _ -> check(done < stopAt || done == 0L && stopAt > 0) }
            }
            assertFalse(File(device.folder, "work/export").exists())
        }
    }

    @Test
    fun theReportsMatchTheDatabaseEvenWhenSomeoneSavesMeanwhile() {
        val device = device("First")
        val stale = device.fixture.engine()
        device.fixture.purchase(device.fixture.snapshot().sources.first { it.name == "First" }.id, 700, ist(2026, 10, 3), title = "Just now")
        var asked = 0
        val out = ByteArrayOutputStream()
        val manifest = device.exporter.write(out, { if (asked++ < 3) stale else device.fixture.engine() }, null, false, Instant.now()) { _, _ -> }
        assertEquals(3, manifest.transactions)
        assertEquals(4, asked)
    }

    @Test
    fun whatCannotBeRestoredChangesNothing() {
        val from = device("First")
        val zip = from.export(null).readBytes()
        val to = device("Second")
        val before = to.contents()
        fun refused(expected: String, bytes: ByteArray) {
            val error = assertThrows(expected, ExportError::class.java) { read(to, bytes) }
            assertTrue("$expected, not: ${error.message}", expected in error.message!!)
            assertFalse(File(to.folder, "work/restore/new").exists())
            assertEquals(LedgerRestore.Outcome.NONE, restoreOf(to).atStart { error("Not asked") })
            assertEquals(before, to.contents())
        }
        refused("only 2026-10-01 to 2026-10-31", from.export(october).readBytes())
        refused("not an export", "Just some text".toByteArray())
        refused("not an export", ByteArray(0))
        refused("not an export", zip(mapOf("photo.jpg" to ByteArray(9))))
        refused("not an export", zip(mapOf("manifest.json" to "{}".toByteArray())))

        val parts = entries(zip)
        val manifest = ExportManifest.read(parts.getValue("manifest.json").decodeToString())
        fun with(change: ExportManifest.() -> ExportManifest, more: Map<String, ByteArray?> = emptyMap()) =
            zip((parts + ("manifest.json" to manifest.change().write().toByteArray()) + more).filterValues { it != null }.mapValues { it.value!! })
        val document = manifest.documents.single()
        refused("newer version", with({ copy(version = 2) }))
        refused("newer version", with({ copy(ledgerVersion = LedgerMigrations.LATEST_VERSION + 1) }))
        refused("free space", with({ copy(documents = listOf(document.copy(size = 1L shl 50))) }))
        refused("no valid ID", with({ copy(documents = listOf(document.copy(id = "../../databases/ledger.db"))) }))
        refused("is missing", with({ this }, mapOf(document.path to null)))
        refused("is missing", with({ copy(documents = emptyList()) }))
        refused("is damaged", with({ this }, mapOf(document.path to ByteArray(400_000))))
        refused("is damaged", with({ this }, mapOf(document.path to ByteArray(400_001))))
        val other = "not a database".repeat(100).toByteArray()
        fun database(bytes: ByteArray) = with({ copy(database = ExportManifest.Packed("ledger.db", bytes.size.toLong(), sha256(bytes))) }, mapOf("ledger.db" to bytes))
        refused("cannot be opened", database(other))
        val holes = parts.getValue("ledger.db").copyOf().also { it.fill(7, it.size / 2, it.size / 2 + 20_000) }
        assertThrows(ExportError::class.java) { read(to, database(holes)) }
        // Cut short anywhere, or with one wrong byte anywhere in what is needed.
        val random = Random(5)
        val needed = 400_000 // The document is stored as it is, near the end.
        repeat(25) { assertThrows(ExportError::class.java) { read(to, zip.copyOf(random.nextInt(needed))) } }
        repeat(25) {
            val wrong = zip.copyOf().also { bytes -> random.nextInt(60, needed).let { at -> bytes[at] = (bytes[at] + 1).toByte() } }
            runCatching { read(to, wrong) }.onSuccess { assertEquals(2, it.transactions) }.onFailure { assertTrue("$it", it is ExportError) }
        }
        restoreOf(to).discard()
        assertEquals(before, to.contents())
    }

    /** Version 1.2 of the app made its exports before records had icons of their own. */
    @Test
    fun anExportOfAnOlderVersionIsBroughtUpToDate() {
        val file = File.createTempFile("old", ".db")
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { connection ->
            for (version in 1..3) SqlScriptSplitter.split(TestLedger.script(version)).forEach { s -> connection.createStatement().use { it.execute(s.sql) } }
            connection.createStatement().use {
                it.execute("INSERT INTO category(id, name, type, icon, created_at, updated_at) VALUES ('c', 'Old times', 'EXPENSE', 'cookie', '2026-01-01T00:00:00.000Z', '2026-01-01T00:00:00.000Z')")
            }
        }
        val bytes = file.readBytes()
        val manifest = ExportManifest(
            "expenses-export", 1, "android", "2026-12-24T00:00:00.000Z", 3, null, "Asia/Kolkata", "INR", 0,
            ExportManifest.Packed("ledger.db", bytes.size.toLong(), sha256(bytes)), true, emptyList(), emptyList(),
        )
        val to = device("Second")
        restore(to, File.createTempFile("old", ".zip").apply { writeBytes(zip(mapOf("manifest.json" to manifest.write().toByteArray(), "ledger.db" to bytes))) })
        val snapshot = Device(to.folder).fixture.snapshot()
        assertEquals("cookie", snapshot.categories.single { it.name == "Old times" }.icon.name)
        assertEquals(LedgerMigrations.LATEST_VERSION, TestLedger.userVersion(openLedger(to.database)))
    }

    @Test
    fun aPathOutsideTheAppIsReplaced() {
        val from = device("First")
        val id = from.fixture.snapshot().attachments.single().id
        File(from.folder, "elsewhere.jpg").writeText("x")
        File(from.files, from.fixture.snapshot().attachments.single().localPath).renameTo(File(from.files, "kept.jpg"))
        from.fixture.driver.execute(null, "UPDATE attachment SET local_path = '../files/kept.jpg', thumbnail_path = '../../x' WHERE id = '$id'", 0)
        val to = Device()
        to.fixture.bank()
        restore(to, from.export(null))
        val record = Device(to.folder).fixture.snapshot().attachments.single()
        assertEquals("attachments/$id.jpg" to "thumbnails/$id.jpg", record.localPath to record.thumbnailPath)
        assertEquals(400_000, File(to.files, record.localPath).length())
        assertTrue(File(to.files, "thumbnails/$id.jpg").exists())
    }

    /** The phone switches off before any one of the steps, and then again before any one of the steps that follow. */
    @Test
    fun anExchangeThatStopsAnywhereIsFinished() {
        val ready = device("Second")
        File(ready.files, "thumbnails").mkdirs()
        val before = ready.contents()
        val zip = device("First").export(null)
        restoreOf(ready).run { zip.inputStream().use { read(it, ::openLedger, { _, _ -> true }) { _, _ -> } }; accept() }
        ready.fixture.driver.close()
        // What another start of the app may leave beside the database.
        File(ready.database.path + "-journal").writeText("")
        for (works in listOf(true, false)) for (first in 0..17) for (second in listOf(0, 2)) {
            val to = Device()
            ready.folder.copyRecursively(to.folder, overwrite = true)
            var outcome: LedgerRestore.Outcome? = null
            for (stop in listOf(first, second, 100)) {
                var left = stop
                val restore = LedgerRestore(File(to.folder, "work/restore"), to.database, to.files) { if (left-- == 0) throw Killed() }
                try {
                    val now = restore.atStart { if (works) openLedger(to.database).close() else error("Does not open") }
                    if (now != LedgerRestore.Outcome.NONE) outcome = now
                    if (now == LedgerRestore.Outcome.RESTORED) restore.confirm()
                } catch (_: Killed) { }
            }
            val now = Device(to.folder)
            if (works) {
                assertEquals(LedgerRestore.Outcome.RESTORED, outcome)
                assertTrue(now.fixture.snapshot().sources.any { it.name == "First" })
                assertEquals(1, File(now.files, "attachments").list()!!.size)
            } else {
                assertEquals(LedgerRestore.Outcome.FAILED, outcome)
                assertEquals("stopped at $first and $second", before, now.contents())
            }
        }
    }

    @Test
    fun aLedgerThatNeverGetsShownGoesBack() {
        val to = device("Second")
        val before = to.contents()
        restoreOf(to).run { device("First").export(null).inputStream().use { read(it, ::openLedger, { _, _ -> true }) { _, _ -> } }; accept() }
        to.fixture.driver.close()
        // It opens, but the app stops every time before it calls confirm.
        repeat(3) { assertEquals(LedgerRestore.Outcome.RESTORED, restoreOf(to).atStart { }) }
        assertEquals(LedgerRestore.Outcome.FAILED, restoreOf(to).atStart { })
        assertEquals(before, Device(to.folder).contents())
        assertEquals(LedgerRestore.Outcome.NONE, restoreOf(to).atStart { })
    }

    /** The latest changes may still be in a file beside the database, which must stay with its own database. */
    @Test
    fun theFilesBesideTheDatabaseGoWithIt() {
        val to = device("Second")
        restoreOf(to).run { device("First").export(null).inputStream().use { read(it, ::openLedger, { _, _ -> true }) { _, _ -> } }; accept() }
        val beside = listOf("-wal", "-shm").map { File(to.database.path + it) }
        beside.forEach { it.writeText("previous") }
        val outcome = restoreOf(to).atStart {
            beside.forEach { assertFalse(it.exists()); it.writeText("restored") }
            error("Does not open")
        }
        assertEquals(LedgerRestore.Outcome.FAILED, outcome)
        beside.forEach { assertEquals("previous", it.readText()) }
    }

    private class Killed : Error()

    private fun read(to: Device, bytes: ByteArray) = restoreOf(to).read(ByteArrayInputStream(bytes), ::openLedger, { _, _ -> true }) { _, _ -> }

    private fun sha256(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun zip(files: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> files.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() } }
    }.toByteArray()

    private fun entries(bytes: ByteArray): Map<String, ByteArray> {
        val file = File.createTempFile("parts", ".zip").apply { writeBytes(bytes) }
        return ZipFile(file).use { zip -> zip.entries().asSequence().associateTo(LinkedHashMap()) { it.name to zip.getInputStream(it).readBytes() } }
    }
}
