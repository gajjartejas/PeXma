package com.gajjartejas.expenses.data.sync

import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.model.AttachmentOwner
import com.gajjartejas.expenses.data.export.BackupPacker
import com.gajjartejas.expenses.data.export.LedgerRestore
import com.gajjartejas.expenses.ledger.ist
import java.io.File
import java.time.Instant
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Android gets to back up, and that a ledger comes back from it. The emulator tests cover Android's own part. */
class BackupPackerTest {
    private val cloud = 25L shl 20

    /** A ledger with documents of these sizes in kilobytes, the first one the newest. */
    private fun device(vararg sizes: Int): Device = Device().apply {
        val bank = fixture.bank("Bank")
        val bought = fixture.purchase(bank, 12_300, ist(2026, 10, 2), title = "Mouse", platform = "Shop")
        sizes.forEachIndexed { index, size ->
            val id = attach(AttachmentOwner.Kind.EXPENSE, bought.expenseId, "$index.jpg", Random(index).nextBytes(size * 1024))
            fixture.driver.execute(null, "UPDATE attachment SET created_at = '2026-10-${28 - index}T10:00:00.000Z' WHERE id = '$id'", 0)
        }
    }

    private fun Device.pack(quota: Long): BackupPacker.Packed? {
        val held = mutableListOf<String>()
        val packer = BackupPacker(
            File(folder, "work/outgoing"), database, files, { JdbcPlainDatabase(it) }, { File(TestLedger.migrationsDir, it).readText() },
        ) { action -> held += "copied"; action() }
        return packer.pack(File(folder, "out/ledger.zip"), quota, Instant.now()).also {
            assertEquals(listOf("copied"), held)
            assertFalse("Nothing is left behind", File(folder, "work/outgoing").exists())
        }
    }

    /** Android hands over the files one by one. The app puts them in place at its next start. */
    private fun Device.receive(packed: BackupPacker.Packed, from: Device, change: (File) -> Unit = {}) {
        val loose = File(folder, "incoming")
        packed.documents.forEach { it.copyTo(File(loose, it.relativeTo(from.files).path)) }
        change(loose)
        restoreOf(this).run {
            packed.ledger.inputStream().use { read(it, ::openLedger, { _, target -> target.writeText("small"); true }, loose) { _, _ -> } }
            accept()
            fixture.driver.close()
            assertEquals(LedgerRestore.Outcome.RESTORED, atStart { openLedger(database).close() })
            confirm()
        }
    }
    private fun Device.names() = fixture.snapshot().attachments.filter { File(files, it.localPath).isFile }.map { it.fileName }.sorted()

    @Test
    fun aLedgerAndItsDocumentsComeBackAsTheyWere() {
        val from = device(300, 20)
        val before = dump(from.fixture.driver)
        val packed = from.pack(cloud)!!
        assertEquals(2 to 2, packed.documents.size to packed.of)
        assertEquals("The ledger in use is not touched", before, dump(from.fixture.driver))
        val to = Device()
        to.receive(packed, from)
        val now = Device(to.folder)
        assertEquals(before, dump(now.fixture.driver))
        for (record in from.fixture.snapshot().attachments)
            assertTrue(File(from.files, record.localPath).readBytes().contentEquals(File(now.files, record.localPath).readBytes()))
    }

    @Test
    fun theNewestDocumentsThatFitGoAlong() {
        val from = device(400, 900, 300, 500, 10)
        val packed = from.pack(1_100L * 1024 + BackupPacker.MARGIN)!!
        // 400 fits, 900 does not, 300 does, 500 does not any more, and 10 does.
        assertEquals(listOf(400, 300, 10), packed.documents.map { (it.length() / 1024).toInt() })
        assertEquals(5, packed.of)
        assertTrue((packed.documents + packed.ledger).sumOf(BackupPacker::sizeInBackup) <= 1_100 * 1024)
        val to = Device()
        to.receive(packed, from)
        val now = Device(to.folder)
        assertEquals("Every document is still listed", 5, now.fixture.snapshot().attachments.size)
        assertEquals(listOf("0.jpg", "2.jpg", "4.jpg"), now.names())
    }

    @Test
    fun withoutRoomForDocumentsTheLedgerGoesAlone() {
        val from = device(2_000, 3_000)
        val packed = from.pack(500L * 1024 + BackupPacker.MARGIN)!!
        assertEquals(0 to 2, packed.documents.size to packed.of)
        val to = Device()
        to.receive(packed, from)
        assertEquals(dump(from.fixture.driver), dump(Device(to.folder).fixture.driver))
    }

    @Test
    fun aLedgerThatIsTooLargeIsNotSentInPart() {
        assertNull(device(10).pack(BackupPacker.MARGIN + 1024))
    }

    @Test
    fun aDamagedDocumentIsLeftOut() {
        val from = device(30, 20)
        val packed = from.pack(cloud)!!
        val to = Device()
        to.receive(packed, from) { loose -> loose.walk().first { it.length() == 30L * 1024 }.appendText("x") }
        assertEquals(listOf("1.jpg"), Device(to.folder).names())
    }
}
