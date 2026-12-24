package com.gajjartejas.expenses.data.sync

import app.cash.sqldelight.db.SqlDriver
import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.core.model.ExpenseStatus
import com.gajjartejas.expenses.core.time.Clock
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.ledger.CategoryDraft
import com.gajjartejas.expenses.ledger.DraftAttachment
import com.gajjartejas.expenses.ledger.ExpenseEdit
import com.gajjartejas.expenses.ledger.LedgerError
import com.gajjartejas.expenses.ledger.LedgerFixture
import com.gajjartejas.expenses.ledger.LedgerSeed
import com.gajjartejas.expenses.ledger.SharedSetting
import com.gajjartejas.expenses.ledger.ist
import com.gajjartejas.expenses.ledger.uuid
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test

/** Syncs real phone ledgers through the real web server, which this test starts from ../web. Skipped if it is not installed. */
class SyncEndToEndTest {
    private class Phone(private val clock: Clock = Clock.System) {
        val fixture = LedgerFixture()
        val replica = SyncReplica(fixture.db, fixture.driver)
        val folder: File = Files.createTempDirectory("phone").toFile()
        val token = SyncServer(address, null).signIn(PASSWORD, "Test phone")
        private val files = object : SyncFiles {
            private fun rows() = fixture.db.syncQueries.attachmentFiles().executeAsList()
            override fun local(id: String) = rows().find { it.id == id }?.let { File(folder, it.local_path) }?.takeIf(File::exists)
            override fun missing() = rows().filter { !File(folder, it.local_path).exists() }
                .map { SyncFiles.Missing(it.id, File(folder, it.local_path), it.checksum) }
            override fun arrived(file: SyncFiles.Missing) = Unit
        }

        fun sync(chunk: Int = 200, whileSyncing: () -> Unit = {}) =
            SyncClient(replica, SyncServer(address, token), files, clock, chunk, whileSyncing).sync()

        fun title(expense: String) = fixture.snapshot().expenseById[expense]?.title
        fun rename(expense: String, title: String) = fixture.writer.records.editExpense(
            ExpenseEdit(expense, title, ist(2026, 10, 5).atZone(com.gajjartejas.expenses.ledger.IST).toLocalDate(), null, null, listOf(LedgerSeed.FOOD), null, null, null, ExpenseStatus.ACTIVE),
        )
    }

    @Test
    fun theExampleLedgerIsTheSameOnBothSides() {
        val a = Phone()
        ExampleLedger.loadInto(a.fixture.writer)
        val before = a.fixture.snapshot().events.toSet()
        val first = a.sync()
        assertTrue("everything was sent", first.sent > 20)
        assertTrue("the example is unchanged", a.fixture.snapshot().events.containsAll(before)) // Other tests add their own.
        val b = Phone()
        b.sync()
        assertSame(a, b)
        assertEquals(a.fixture.snapshot().balances, b.fixture.snapshot().balances)
        assertEquals(0, a.sync().received)
        assertEquals(0, a.sync().sent)
    }

    @Test
    fun theNewestEditWinsAndEditsDuringASyncAreKept() {
        val a = Phone()
        val b = Phone()
        val expense = a.fixture.purchase(a.fixture.card(), 1_000, ist(2026, 10, 2)).expenseId
        a.sync(); b.sync()
        a.rename(expense, "Older"); Thread.sleep(5); b.rename(expense, "Newer")
        b.sync(); a.sync(); b.sync()
        assertEquals("Newer", a.title(expense))
        assertSame(a, b)

        b.rename(expense, "From B"); b.sync(); Thread.sleep(5)
        a.sync(whileSyncing = { a.rename(expense, "During the sync") })
        assertEquals("During the sync", a.title(expense))
        a.sync(); b.sync()
        assertEquals("During the sync", b.title(expense))
        assertSame(a, b)
    }

    @Test
    fun aPhoneWithAWrongClockNeitherAlwaysWinsNorLoses() {
        val ahead = Phone { Instant.now().plusSeconds(7 * 3600) }
        val b = Phone()
        val expense = b.fixture.purchase(b.fixture.card(), 1_000, ist(2026, 10, 2)).expenseId
        b.sync(); ahead.sync()
        ahead.rename(expense, "Earlier, by the fast clock")
        ahead.fixture.db.syncQueries.setChangeTime(com.gajjartejas.expenses.core.time.Iso.instant(Instant.now().plusSeconds(7 * 3600)), "expense", expense)
        ahead.sync(); Thread.sleep(50)
        b.sync(); b.rename(expense, "Later, by the right clock")
        b.sync(); ahead.sync()
        assertEquals("Later, by the right clock", ahead.title(expense))
    }

    @Test
    fun receiptsTravelAndAreChecked() {
        val a = Phone()
        val expense = a.fixture.purchase(a.fixture.card(), 1_000, ist(2026, 10, 2)).expenseId
        val bytes = Random(7).nextBytes(300_000)
        val id = uuid()
        val path = "attachments/$id.jpg"
        File(a.folder, path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        val sum = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        a.fixture.writer.records.attach(AttachmentOwner(AttachmentOwner.Kind.EXPENSE, expense), DraftAttachment(id, "r.jpg", path, "image/jpeg", AttachmentType.IMAGE, bytes.size.toLong(), sum, null))
        assertEquals(0, a.sync().filesNotSent)
        val b = Phone()
        assertTrue(b.sync().filesReceived >= 1)
        assertTrue(File(b.folder, path).readBytes().contentEquals(bytes))
        assertEquals(0, b.sync().filesReceived)
    }

    @Test
    fun removingTheExampleReachesTheServerAndOtherPhones() {
        val a = Phone(); val b = Phone()
        ExampleLedger.loadInto(a.fixture.writer)
        a.sync(); b.sync()
        assertTrue(ExampleLedger.isLoaded(b.fixture.snapshot()))
        // B records its own payment from an example account that A is deleting at the same time.
        val hdfc = b.fixture.snapshot().sources.first { it.name == "HDFC Savings" }.id
        val mine = b.fixture.purchase(hdfc, 5_000, ist(2026, 10, 30), title = "Mine", platform = "Mine")
        ExampleLedger.removeFrom(a.fixture.writer, a.replica)
        a.sync(); b.sync(); a.sync(); b.sync()
        assertSame(a, b)
        val left = a.fixture.snapshot()
        assertEquals(listOf(hdfc), left.sources.map { it.id }.filter(ExampleLedger::owns))
        assertTrue(left.events.none { ExampleLedger.owns(it.id) })
        assertTrue(left.events.any { it.id == mine.transactionId })
    }

    @Test
    fun anyMixOfEditsAndSyncsEndsTheSame() {
        for (seed in 1..4) {
            val random = Random(seed)
            val phones = List(3) { Phone() }
            phones[0].fixture.bank(); phones[1].fixture.card()
            repeat(250) {
                val phone = phones.random(random)
                if (random.nextInt(6) == 0) {
                    phone.sync(chunk = 1 + random.nextInt(9), whileSyncing = { if (random.nextInt(3) == 0) repeat(3) { edit(phone, random) } })
                } else edit(phone, random)
            }
            repeat(3) { phones.forEach { it.sync() } }
            phones.drop(1).forEach { assertSame(phones[0], it) }
            assertEquals("nothing keeps travelling (seed $seed)", 0, phones.sumOf { it.sync().run { received + sent } })
        }
    }

    private fun edit(phone: Phone, random: Random) = phone.fixture.run {
        val data = snapshot()
        val purchases = data.events.filter { it.type.name == "PURCHASE" }
        val credits = data.events.filter { it.type.name == "CASHBACK" }
        val source = data.sources.randomOrNull(random)?.id ?: return
        val purchase = purchases.randomOrNull(random)
        val at = ist(2026, 10, 1 + random.nextInt(28))
        val category = listOf(LedgerSeed.FOOD, LedgerSeed.GROCERIES, LedgerSeed.SHOPPING, LedgerSeed.ELECTRONICS).random(random)
        try {
            when (random.nextInt(12)) {
                10 -> ExampleLedger.loadInto(writer)
                11 -> ExampleLedger.removeFrom(writer, phone.replica)
                0, 1, 2 -> purchase(source, 100L * (1 + random.nextInt(500)), at, "Purchase ${random.nextInt(1000)}", categories = listOf(category), platform = "Shop ${random.nextInt(6)}")
                3 -> cashback(source, 100L * (1 + random.nextInt(20)), at, purchase?.id.takeIf { random.nextBoolean() })
                4 -> if (purchase != null && credits.isNotEmpty()) writer.linkCashback(credits.random(random).id, purchase.id, uuid())
                5 -> if (credits.isNotEmpty()) writer.unlinkCashback(credits.random(random).id)
                6 -> data.expenses.randomOrNull(random)?.let { phone.rename(it.id, "Renamed ${random.nextInt(1000)}") }
                7 -> purchase?.let { writer.splitCategories(it.id, listOf(LedgerSeed.FOOD to 1L, LedgerSeed.ELECTRONICS to it.amountMinor - 1)) }
                8 -> writer.records.saveCategory(CategoryDraft(category, "Name ${random.nextInt(1000)}", CategoryType.EXPENSE))
                9 -> writer.records.saveSetting(SharedSetting.CURRENCY, listOf("INR", "USD", "EUR").random(random))
                else -> Unit
            }
        } catch (_: LedgerError) {
            // A rule refused it, as it would for a person.
        }
        Unit
    }

    @Test
    fun problemsAreExplained() {
        assertEquals(SyncError.Kind.SIGNED_OUT, assertThrows(SyncError::class.java) { SyncServer(address, null).signIn("wrong password", "x") }.kind)
        assertEquals(SyncError.Kind.OFFLINE, assertThrows(SyncError::class.java) { SyncServer("http://localhost:1", null).signIn("x", "x") }.kind)
        val phone = Phone()
        SyncServer(address, phone.token).signOut()
        assertEquals(SyncError.Kind.SIGNED_OUT, assertThrows(SyncError::class.java) { phone.sync() }.kind)
        val other = ServerSocket(0).use { socket ->
            Thread { runCatching { socket.accept().use { it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 2\r\n\r\nhi".toByteArray()) } } }.start()
            assertThrows(SyncError::class.java) { SyncServer("http://localhost:${socket.localPort}", null).signIn("x", "x") }
        }
        assertTrue(other.message!!, other.kind != SyncError.Kind.SIGNED_OUT)
    }

    private fun assertSame(a: Phone, b: Phone) {
        assertEquals(dump(a.fixture.driver), dump(b.fixture.driver))
        assertEquals(emptyList<List<String?>>(), TestLedger.strings(b.fixture.driver, "PRAGMA foreign_key_check"))
    }

    companion object {
        private const val PASSWORD = "a test password"
        private lateinit var address: String
        private var server: Process? = null

        @BeforeClass @JvmStatic
        fun startServer() {
            val web = File(TestLedger.migrationsDir.absoluteFile.parentFile, "web")
            val tsx = File(web, "node_modules/.bin/tsx")
            assumeTrue("Run npm install in web/ to include this test", tsx.exists() && runCatching { ProcessBuilder("node", "--version").start().waitFor() }.getOrDefault(1) == 0)
            val port = ServerSocket(0).use { it.localPort }
            address = "http://localhost:$port"
            val process = ProcessBuilder(tsx.path, "src/main.ts").directory(web).redirectErrorStream(true).apply {
                environment() += mapOf("PORT" to "$port", "PUBLIC_URL" to address, "DATA_DIR" to Files.createTempDirectory("web").toString())
            }.start()
            server = process
            val output = process.inputStream.bufferedReader()
            val code = generateSequence { output.readLine() }.firstNotNullOf { Regex("Setup code: (\\S+)").find(it)?.groupValues?.get(1) }
            Thread { output.forEachLine { println("server: $it") } }.apply { isDaemon = true }.start()
            (URL("$address/setup").openConnection() as HttpURLConnection).run {
                requestMethod = "POST"; doOutput = true; instanceFollowRedirects = false
                outputStream.use { it.write("code=$code&password=${PASSWORD.replace(' ', '+')}&repeat=${PASSWORD.replace(' ', '+')}".toByteArray()) }
                check(responseCode == 303) { "Setup answered $responseCode" }
            }
        }

        @AfterClass @JvmStatic
        fun stopServer() {
            server?.run { destroy(); waitFor(10, TimeUnit.SECONDS) }
        }

        /** Every synced table as text. Until someone edits a built-in record, its creation time differs per device. */
        private fun dump(driver: SqlDriver): String {
            val untouched = TestLedger.strings(driver, "SELECT record_id FROM sync_change WHERE changed_at < '1971'").map { it.single() }.toSet()
            return TestLedger.strings(driver, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'sync_%' ORDER BY name").joinToString("\n") { (table) ->
                val columns = TestLedger.strings(driver, "SELECT name FROM pragma_table_info('$table')").map { it.single()!! }
                val rows = TestLedger.strings(driver, "SELECT ${columns.joinToString()} FROM $table", columns.size).map { row ->
                    if (row.first() in untouched) row.filterIndexed { index, _ -> !columns[index].endsWith("ted_at") } else row
                }
                "$table\n" + rows.map { it.toString() }.sorted().joinToString("\n")
            }
        }
    }
}

/** What someone types as the server address. */
class ServerAddressTest {
    @Test
    fun acceptsDomainsAndRefusesAnythingUnsafe() {
        mapOf(
            "expenses.example.com" to "https://expenses.example.com", " https://Expenses.Example.com/ " to "https://expenses.example.com",
            "expenses.example.com:8443" to "https://expenses.example.com:8443", "http://expenses.example.com" to null, "example" to null, "" to null,
            "https://user:pass@example.com" to null, "https://example.com/path" to null, "ftp://example.com" to null, "http://10.0.2.2:3000" to null,
        ).forEach { (typed, expected) -> assertEquals(typed, expected, SyncServer.address(typed, allowLocal = false)) }
        assertEquals("http://10.0.2.2:3000", SyncServer.address("http://10.0.2.2:3000", allowLocal = true))
        assertFalse(SyncServer.address("http://192.168.1.5", allowLocal = true) != null)
    }
}
