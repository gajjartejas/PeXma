package com.gajjartejas.expenses.data.sync

import app.cash.sqldelight.db.SqlDriver
import com.gajjartejas.expenses.TestLedger
import com.gajjartejas.expenses.core.model.ExpenseStatus
import com.gajjartejas.expenses.core.time.Clock
import com.gajjartejas.expenses.ledger.ExpenseEdit
import com.gajjartejas.expenses.ledger.LedgerFixture
import com.gajjartejas.expenses.ledger.LedgerSeed
import com.gajjartejas.expenses.ledger.ist
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

const val PASSWORD = "a test password"

/** The real web server from ../web, with its own empty ledger. Tests that need it are skipped if it is not installed. */
class TestServer private constructor(val address: String, private val process: Process) {
    fun stop() {
        process.destroy()
        process.waitFor(10, TimeUnit.SECONDS)
    }

    companion object {
        fun start(): TestServer {
            val web = File(TestLedger.migrationsDir.absoluteFile.parentFile, "web")
            val tsx = File(web, "node_modules/.bin/tsx")
            assumeTrue("Run npm install in web/ to include this test", tsx.exists() && runCatching { ProcessBuilder("node", "--version").start().waitFor() }.getOrDefault(1) == 0)
            val port = ServerSocket(0).use { it.localPort }
            val address = "http://localhost:$port"
            val process = ProcessBuilder(tsx.path, "src/main.ts").directory(web).redirectErrorStream(true).apply {
                environment() += mapOf("PORT" to "$port", "PUBLIC_URL" to address, "DATA_DIR" to Files.createTempDirectory("web").toString())
            }.start()
            val output = process.inputStream.bufferedReader()
            val code = generateSequence { output.readLine() }.firstNotNullOf { Regex("Setup code: (\\S+)").find(it)?.groupValues?.get(1) }
            Thread { output.forEachLine { println("server: $it") } }.apply { isDaemon = true }.start()
            (URL("$address/setup").openConnection() as HttpURLConnection).run {
                requestMethod = "POST"; doOutput = true; instanceFollowRedirects = false
                outputStream.use { it.write("code=$code&password=${PASSWORD.replace(' ', '+')}&repeat=${PASSWORD.replace(' ', '+')}".toByteArray()) }
                check(responseCode == 303) { "Setup answered $responseCode" }
            }
            return TestServer(address, process)
        }
    }
}

/** A phone with its own ledger, signed in to a server. */
class Phone(
    private val address: String,
    private val clock: Clock = Clock.System,
    val fixture: LedgerFixture = LedgerFixture(),
    val folder: File = Files.createTempDirectory("phone").toFile(),
    val token: String = SyncServer(address, null).signIn(PASSWORD, "Test phone"),
) {
    val replica = SyncReplica(fixture.db, fixture.driver)
    private val files = object : SyncFiles {
        private fun rows() = fixture.db.syncQueries.attachmentFiles().executeAsList()
        override fun local(id: String) = rows().find { it.id == id }?.let { File(folder, it.local_path) }?.takeIf(File::exists)
        override fun missing() = rows().filter { !File(folder, it.local_path).exists() }
            .map { SyncFiles.Missing(it.id, File(folder, it.local_path), it.checksum) }
        override fun largerThan(bytes: Long) = fixture.db.syncQueries.largeFiles(bytes).executeAsList().count { File(folder, it).exists() }
        override fun arrived(file: SyncFiles.Missing) = Unit
    }

    fun sync(chunk: Int = 200, whileSyncing: () -> Unit = {}, progress: (Int, Int, Int) -> Unit = { _, _, _ -> }) =
        SyncClient(replica, SyncServer(address, token), files, clock, chunk, progress, whileSyncing).sync()

    fun title(expense: String) = fixture.snapshot().expenseById[expense]?.title
    fun rename(expense: String, title: String) = fixture.writer.records.editExpense(
        ExpenseEdit(expense, title, ist(2026, 10, 5).atZone(com.gajjartejas.expenses.ledger.IST).toLocalDate(), null, null, listOf(LedgerSeed.FOOD), null, null, null, ExpenseStatus.ACTIVE),
    )
}

/** Every synced table as text. Until someone edits a built-in record, its creation time differs per device. */
fun dump(driver: SqlDriver, skip: Set<String> = emptySet()): String {
    val untouched = TestLedger.strings(driver, "SELECT record_id FROM sync_change WHERE changed_at < '1971'").map { it.single() }.toSet()
    return TestLedger.strings(driver, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'sync_%' ORDER BY name").filter { it.single() !in skip }.joinToString("\n") { (table) ->
        val columns = TestLedger.strings(driver, "SELECT name FROM pragma_table_info('$table')").map { it.single()!! }
        val rows = TestLedger.strings(driver, "SELECT ${columns.joinToString()} FROM $table", columns.size).map { row ->
            if (row.first() in untouched) row.filterIndexed { index, _ -> !columns[index].endsWith("ted_at") } else row
        }
        "$table\n" + rows.map { it.toString() }.sorted().joinToString("\n")
    }
}

fun assertSame(a: Phone, b: Phone) {
    assertEquals(dump(a.fixture.driver), dump(b.fixture.driver))
    assertEquals(emptyList<List<String?>>(), TestLedger.strings(b.fixture.driver, "PRAGMA foreign_key_check"))
}
