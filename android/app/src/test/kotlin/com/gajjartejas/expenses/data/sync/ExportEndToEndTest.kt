package com.gajjartejas.expenses.data.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.EntryDirection
import com.gajjartejas.expenses.core.model.PaymentMethodType
import com.gajjartejas.expenses.core.model.TransactionType
import com.gajjartejas.expenses.core.time.DateRange
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.data.export.ExportManifest
import com.gajjartejas.expenses.data.export.LedgerExport
import com.gajjartejas.expenses.data.export.LedgerRestore
import com.gajjartejas.expenses.data.export.PlainDatabase
import com.gajjartejas.expenses.ledger.CategoryDraft
import com.gajjartejas.expenses.ledger.DraftAttachment
import com.gajjartejas.expenses.ledger.IconDraft
import com.gajjartejas.expenses.ledger.LedgerFixture
import com.gajjartejas.expenses.ledger.LedgerSeed
import com.gajjartejas.expenses.ledger.MethodDraft
import com.gajjartejas.expenses.ledger.PlatformDraft
import com.gajjartejas.expenses.ledger.SourceDraft
import com.gajjartejas.expenses.ledger.balances
import com.gajjartejas.expenses.ledger.ist
import com.gajjartejas.expenses.ledger.uuid
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.file.Files
import java.security.MessageDigest
import java.sql.DriverManager
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipFile
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A copy of a ledger on the JVM. */
class JdbcPlainDatabase(file: File, private val version: String? = null) : PlainDatabase {
    private val connection = DriverManager.getConnection("jdbc:sqlite:${file.path}")

    override fun execute(sql: String, vararg values: String) {
        connection.prepareStatement(sql).use { statement ->
            values.forEachIndexed { i, value -> statement.setString(i + 1, value) }
            statement.execute()
        }
    }

    override fun column(sql: String): List<String?> = if (version != null && "sqlite_version" in sql) listOf(version) else connection.createStatement().use { statement ->
        if (!statement.execute(sql)) emptyList() else statement.resultSet.use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
    }

    override fun close() = connection.close()
}

/** A phone's ledger and documents in a folder, as they are on a device. */
class Device(val folder: File = Files.createTempDirectory("device").toFile(), sqlite: String? = null) {
    val database = File(folder, "databases/ledger.db").apply { parentFile.mkdirs() }
    val files = File(folder, "files").apply { mkdirs() }
    val fixture by lazy { LedgerFixture("jdbc:sqlite:${database.path}") }
    val exporter = LedgerExport(
        File(folder, "work/export"), database, fixture.db, { TestLedger.scalarLong(fixture.driver, "SELECT max(seq) FROM sync_change") },
        { File(TestLedger.migrationsDir, it).readText() }, { JdbcPlainDatabase(it, sqlite) }, { File(files, it.localPath) },
    )

    fun export(period: DateRange?, withDocuments: Boolean = true): File = File.createTempFile("export", ".zip").also { zip ->
        zip.outputStream().use { exporter.write(it, fixture::engine, period, withDocuments, Instant.now()) { _, _ -> } }
    }

    fun attach(kind: AttachmentOwner.Kind, owner: String, name: String, bytes: ByteArray): String {
        val draft = store(name, bytes)
        fixture.writer.records.attach(AttachmentOwner(kind, owner), draft)
        return draft.id
    }

    /** Puts a file where the app keeps them. */
    fun store(name: String, bytes: ByteArray): DraftAttachment {
        val id = uuid()
        val path = "attachments/$id.${name.substringAfterLast('.')}"
        File(files, path).apply { parentFile.mkdirs(); writeBytes(bytes) }
        val sum = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return DraftAttachment(id, name, path, "image/jpeg", AttachmentType.IMAGE, bytes.size.toLong(), sum, null)
    }
}

/** The files of an export, with the database as one text per table. */
class Unpacked(zip: File) {
    val texts: Map<String, String>
    val documents: Map<String, String>
    val manifest: ExportManifest
    val database = File.createTempFile("ledger", ".db")
    val raw: Map<String, ByteArray>

    init {
        ZipFile(zip).use { file ->
            raw = file.entries().asSequence().associate { it.name to file.getInputStream(it).readBytes() }
        }
        texts = raw.filterKeys { it.endsWith(".csv") }.mapValues { it.value.decodeToString() }
        documents = raw.filterKeys { it.startsWith("Documents/") }.mapValues { (_, bytes) -> "${bytes.size} ${bytes.contentHashCode()}" }
        manifest = ExportManifest.read(raw.getValue(ExportManifest.FILE).decodeToString())
        database.writeBytes(raw.getValue(ExportManifest.DATABASE))
    }

    fun dump(skip: Set<String> = emptySet()): String = JdbcSqliteDriver("jdbc:sqlite:${database.path}").use { com.gajjartejas.expenses.data.sync.dump(it, skip) }
}

/** The phone and the web app export the same ledger. Both must write the same files. */
class ExportEndToEndTest {
    @Test
    fun bothAppsMakeTheSameFiles() {
        val server = TestServer.start()
        try {
            val device = Device()
            fillWithEverything(device)
            val token = SyncServer(server.address, null).signIn(PASSWORD, "Test phone")
            val phone = Phone(server.address, fixture = device.fixture, folder = device.files, token = token)
            assertEquals(0, phone.sync().filesNotSent)
            val cookie = signIn(server.address)
            val periods = listOf(
                null, DateRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)), DateRange(LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 3)),
                DateRange(LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31)), DateRange(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 31)),
            )
            for (period in periods) {
                val query = if (period == null) "period=all" else "period=custom&from=${period.from}&to=${period.to}"
                val web = Unpacked(download("${server.address}/export/download?$query&documents=1", cookie))
                val app = Unpacked(device.export(period))
                assertEquals("$period", web.texts, app.texts)
                assertEquals("$period", web.documents, app.documents)
                assertEquals("$period", period == null, "Documents/Removed/wrong.jpg" in app.documents)
                assertEquals("$period", period == null, "Documents/Payment methods/Unused - unused.png" in app.documents)
                assertTrue("$period", "Documents/Categories/Food - food.png" in app.documents && app.documents.keys.any { it.endsWith("- dollars.png") })
                assertEquals(web.manifest.copy(madeBy = "", createdAt = "", database = app.manifest.database, documents = emptyList()), app.manifest.copy(madeBy = "", createdAt = "", documents = emptyList()))
                assertEquals(web.manifest.documents.toSet(), app.manifest.documents.toSet())
                assertEquals("$period", web.dump(), app.dump())
            }

            // What the web app made can be restored here, and gives the same ledger with the same documents.
            val target = Device()
            target.fixture.bank("Only here")
            restore(target, download("${server.address}/export/download?period=all&documents=1", cookie))
            val restored = Device(target.folder)
            assertEquals(dump(device.fixture.driver, emptySet()), dump(restored.fixture.driver, emptySet()))
            assertEquals(device.fixture.snapshot().balances, restored.fixture.snapshot().balances)
            for (record in restored.fixture.snapshot().attachments)
                assertTrue(record.fileName, File(restored.files, record.localPath).readBytes().contentEquals(File(device.files, record.localPath).readBytes()))
        } finally {
            server.stop()
        }
    }

    /** One of everything that an export has to get right. */
    private fun fillWithEverything(device: Device) = device.fixture.run {
        ExampleLedger.loadInto(writer)
        val card = card(); val bank = bank("=HYPERLINK(\"x\")"); val dollars = bank("Dollars, \"US\"", 1_000_00, "USD")
        val upi = method("+UPI", PaymentMethodType.UPI)
        val old = purchase(card, 4_500_050, ist(2026, 9, 3), title = "Laptop / \"15 inch\", 🎒 ${"very long name ".repeat(8)}", lines = listOf(item("Laptop\nsleeve", 3_000_033, 1.5)), platform = "क्रोमा")
        val split = purchase(bank, 100_001, ist(2026, 10, 1, 0, 0), title = "@Groceries", categories = listOf(LedgerSeed.FOOD, LedgerSeed.GROCERIES), allocations = listOf(LedgerSeed.FOOD to 33_334L, LedgerSeed.GROCERIES to 66_667L), methodId = upi)
        purchase(bank, 9_900, ist(2026, 10, 31, 23, 59), title = "Midnight", platform = null)
        purchase(bank, 9_901, ist(2026, 11, 1, 0, 0), title = "Later", platform = null)
        purchase(dollars, 1_250, ist(2026, 10, 9), title = "Domain", currency = "USD")
        purchase(card, 2_000, ist(2026, 10, 12), title = "Abroad", currency = "EUR", billed = 185_000)
        purchase(card, 7_700, ist(2026, 10, 30), title = "Waiting", pending = true)
        val reward = cashback(card, 5_000, ist(2026, 10, 5), old.transactionId)
        reversal(reward, 5_000, ist(2026, 11, 3))
        standalone(bank, TransactionType.INTEREST, EntryDirection.CREDIT, 12_345, ist(2026, 10, 31))
        standalone(bank, TransactionType.BANK_FEE, EntryDirection.DEBIT, 590, ist(2026, 11, 3))
        val bytes = Random(3)
        device.attach(AttachmentOwner.Kind.EXPENSE, old.expenseId, "bill?.jpg", bytes.nextBytes(300_000))
        repeat(3) { device.attach(AttachmentOwner.Kind.EXPENSE, split.expenseId, "IMG.jpg", bytes.nextBytes(10 + it)) }
        device.attach(AttachmentOwner.Kind.TRANSACTION, reward, "${"n".repeat(120)}.pdf", bytes.nextBytes(50))
        device.attach(AttachmentOwner.Kind.SOURCE, card, "card.jpg", bytes.nextBytes(70))
        device.attach(AttachmentOwner.Kind.ITEM, snapshot().items.first { it.name.startsWith("Laptop") }.id, "manual.jpg", ByteArray(0))
        val removed = device.attach(AttachmentOwner.Kind.EXPENSE, old.expenseId, "wrong.jpg", bytes.nextBytes(20))
        writer.records.detach(AttachmentOwner(AttachmentOwner.Kind.EXPENSE, old.expenseId), removed)
        // Icons of every kind. Pictures come along with what they stand for.
        fun picture(name: String) = IconDraft(picture = device.store("$name.png", bytes.nextBytes(90)))
        val before = snapshot()
        now = now.plusSeconds(60) // A built-in category that changes in the moment it was made would count as untouched.
        writer.records.saveMethod(MethodDraft(upi, "+UPI", PaymentMethodType.UPI, picture("upi")))
        writer.records.saveMethod(MethodDraft(method("Unused", PaymentMethodType.OTHER), "Unused", PaymentMethodType.OTHER, picture("unused")))
        writer.records.saveCategory(before.categories.first { it.id == LedgerSeed.FOOD }.run { CategoryDraft(id, name, type, parentId, picture("food")) })
        before.platforms.first { it.name == "क्रोमा" }.let { writer.records.savePlatform(PlatformDraft(it.id, it.name, icon = picture("croma"))) }
        before.sources.first { it.id == dollars }.let { writer.records.saveSource(SourceDraft(it.id, it.name, it.type, it.currency, it.openingBalanceMinor, icon = picture("dollars"))) }
        writer.records.setExpenseArchived(split.expenseId, true)
        Unit
    }

    private fun signIn(address: String): String = (URL("$address/login").openConnection() as HttpURLConnection).run {
        requestMethod = "POST"; doOutput = true; instanceFollowRedirects = false
        setRequestProperty("Origin", address)
        outputStream.use { it.write("password=${URLEncoder.encode(PASSWORD, "UTF-8")}".toByteArray()) }
        check(responseCode == 303) { "Sign-in answered $responseCode" }
        headerFields.filterKeys { it.equals("set-cookie", true) }.values.flatten().joinToString("; ") { it.substringBefore(';') }
    }

    private fun download(address: String, cookie: String): File = File.createTempFile("web", ".zip").also { zip ->
        (URL(address).openConnection() as HttpURLConnection).run {
            setRequestProperty("Cookie", cookie)
            check(responseCode == 200) { "Export answered $responseCode" }
            inputStream.use { input -> zip.outputStream().use(input::copyTo) }
        }
    }
}

/** Reads an export on a device and starts its app again. */
fun restore(device: Device, zip: File): LedgerRestore = restoreOf(device).apply {
    zip.inputStream().use { read(it, ::openLedger, { _, target -> target.writeText("small"); true }) { _, _ -> } }
    accept()
    device.fixture.driver.close()
    assertEquals(LedgerRestore.Outcome.RESTORED, atStart { openLedger(device.database).close() })
    confirm()
}

fun restoreOf(device: Device) = LedgerRestore(File(device.folder, "work/restore"), device.database, device.files)
fun openLedger(file: File) = TestLedger.open("jdbc:sqlite:${file.path}").first
