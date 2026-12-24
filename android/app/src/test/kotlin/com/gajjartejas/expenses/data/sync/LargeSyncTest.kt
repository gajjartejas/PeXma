package com.gajjartejas.expenses.data.sync

import com.gajjartejas.expenses.TestLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LargeSyncTest {
    @Test
    fun aLargeLedgerGoesOnWhereItWasInterrupted() {
        val server = TestServer.start()
        try {
            val a = Phone(server.address)
            a.fixture.fill(1_500)
            val records = TestLedger.scalarLong(a.fixture.driver, "SELECT count(*) FROM sync_change").toInt()

            /** Syncs until done, losing the connection every few parts. Returns how many records went one way in all. */
            fun persist(phone: Phone, count: (sent: Int, received: Int) -> Int): Int {
                var moved = 0
                repeat(200) {
                    var parts = 0
                    var now = 0
                    try {
                        phone.sync(chunk = 100) { sent, _, received ->
                            now = count(sent, received)
                            if (++parts == 5) throw SyncError("Connection lost", SyncError.Kind.OFFLINE)
                        }
                        return moved + now
                    } catch (error: SyncError) {
                        if (error.message != "Connection lost") throw error
                        moved += now
                    }
                }
                throw AssertionError("It never finished")
            }
            val sent = persist(a) { sent, _ -> sent }
            assertTrue("$sent sent for $records records", sent in records * 9 / 10..records * 11 / 10)
            val b = Phone(server.address)
            val received = persist(b) { _, received -> received }
            assertTrue("$received received for $records records", received in records * 9 / 10..records * 11 / 10)
            repeat(2) { a.sync(); b.sync() }
            assertSame(a, b)
            assertEquals(0, a.sync().sent + b.sync().received)
        } finally {
            server.stop()
        }
    }
}
