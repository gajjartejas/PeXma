package com.gajjartejas.expenses.data.sync

import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.core.model.AttachmentType
import com.gajjartejas.expenses.core.model.CategoryType
import com.gajjartejas.expenses.core.time.Clock
import com.gajjartejas.expenses.data.ExampleLedger
import com.gajjartejas.expenses.ledger.CategoryDraft
import com.gajjartejas.expenses.ledger.DraftAttachment
import com.gajjartejas.expenses.ledger.LedgerError
import com.gajjartejas.expenses.ledger.LedgerSeed
import com.gajjartejas.expenses.ledger.SharedSetting
import com.gajjartejas.expenses.ledger.balances
import com.gajjartejas.expenses.ledger.ist
import com.gajjartejas.expenses.ledger.uuid
import java.io.File
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.security.MessageDigest
import java.time.Instant
import kotlin.random.Random
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/** Syncs real phone ledgers through the real web server, which this test starts from ../web. Skipped if it is not installed. */
class SyncEndToEndTest {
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
        // One byte more than the server accepts: it is not sent at all, and the phone can say so.
        val large = uuid()
        val largePath = "attachments/$large.mp4"
        RandomAccessFile(File(a.folder, largePath), "rw").use { it.setLength((100L shl 20) + 1) }
        a.fixture.writer.records.attach(AttachmentOwner(AttachmentOwner.Kind.EXPENSE, expense), DraftAttachment(large, "v.mp4", largePath, "video/mp4", AttachmentType.OTHER, (100L shl 20) + 1, null, null))
        val result = a.sync()
        assertEquals(1, result.filesTooLarge)
        assertEquals(0, result.filesNotSent)
        assertEquals(100L shl 20, result.maxFileBytes)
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

    /** The connection breaks right after something was left out, so the next sync must still know that it has to come again. */
    @Test
    fun whatAnInterruptedDownloadLeftOutComesAgain() {
        val a = Phone(); val b = Phone()
        ExampleLedger.loadInto(a.fixture.writer)
        a.sync(); b.sync()
        // A keeps using an example account while B deletes the example, offline.
        val hdfc = a.fixture.snapshot().sources.first { it.name == "HDFC Savings" }.id
        val mine = a.fixture.purchase(hdfc, 5_000, ist(2026, 10, 30), title = "Mine", platform = "Mine")
        a.sync()
        for (stopAfter in 1..60) {
            var parts = 0
            try {
                b.sync(chunk = 1, whileSyncing = { if (ExampleLedger.isLoaded(b.fixture.snapshot())) ExampleLedger.removeFrom(b.fixture.writer, b.replica) }) { _, _, received ->
                    if (received > 0 && ++parts == stopAfter) throw SyncError("Connection lost", SyncError.Kind.OFFLINE)
                }
            } catch (error: SyncError) {
                if (error.message != "Connection lost") throw error
            }
        }
        repeat(3) { a.sync(); b.sync() }
        assertSame(a, b)
        assertTrue(b.fixture.snapshot().events.any { it.id == mine.transactionId })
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
                    // One sync in four loses its connection somewhere along the way.
                    val drops = random.nextInt(4) == 0
                    try {
                        phone.sync(chunk = 1 + random.nextInt(9), whileSyncing = { if (random.nextInt(3) == 0) repeat(3) { edit(phone, random) } }) { _, _, _ ->
                            if (drops && random.nextInt(8) == 0) throw SyncError("Connection lost", SyncError.Kind.OFFLINE)
                        }
                    } catch (error: SyncError) {
                        if (error.message != "Connection lost") throw error
                    }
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

    companion object {
        private var server: TestServer? = null
        private val address get() = server!!.address

        @BeforeClass @JvmStatic
        fun startServer() { server = TestServer.start() }

        @AfterClass @JvmStatic
        fun stopServer() { server?.stop() }
    }

    private fun Phone(clock: Clock = Clock.System) = Phone(address, clock)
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
