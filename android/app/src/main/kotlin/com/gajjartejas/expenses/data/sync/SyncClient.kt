package com.gajjartejas.expenses.data.sync

import com.gajjartejas.expenses.core.time.Clock
import com.gajjartejas.expenses.core.time.Iso
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A failed sync, worded for the user. Nothing is lost: unsent changes stay on the phone for the next try. */
class SyncError(message: String, val kind: Kind) : Exception(message) {
    enum class Kind {
        /** No connection, or the server is not answering. Trying again later helps. */
        OFFLINE,

        /** The password was wrong or this phone's access was removed. */
        SIGNED_OUT,

        /** A change refers to a record that another device deleted. Taking the server's changes first settles it. */
        MISSING_RECORD,
        REFUSED,
    }
}

@Serializable
private data class Status(val protocol: Int, val clock: String, val reset: Boolean, val maxFileBytes: Long)

@Serializable
private data class Push(val changes: List<Change>)

@Serializable
private data class Page(val changes: List<Change>, val cursor: Long, val more: Boolean, val latest: Long, val wantedFiles: List<String>)

/** The server's HTTP API. All calls block, so callers run them off the main thread. */
class SyncServer(private val address: String, private val token: String?) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Exchanges the password for a token that can be revoked on the server. The password is not kept. */
    fun signIn(password: String, deviceName: String): String {
        val body = buildJsonObject { put("password", password); put("name", deviceName) }.toString()
        return parse<JsonObject>(send("POST", "/api/devices", body))["token"]?.jsonPrimitive?.content ?: throw notALedger()
    }

    fun signOut() {
        send("DELETE", "/api/devices/current", null)
    }

    internal inline fun <reified T> get(path: String): T = parse(send("GET", path, null))
    internal inline fun <reified B, reified T> post(path: String, body: B): T = parse(send("POST", path, json.encodeToString(body)))

    /** Returns false when the server refuses this file, for example because it is too large. */
    fun upload(id: String, file: File): Boolean {
        val connection = open("PUT", "/api/files/$id")
        return connection.answer {
            doOutput = true
            setRequestProperty("Content-Type", "application/octet-stream")
            setFixedLengthStreamingMode(file.length())
            file.inputStream().use { input -> outputStream.use(input::copyTo) }
            if (responseCode in listOf(404, 413, 422)) false else { check(); true }
        }
    }

    /** Returns false when the server does not have the file yet. */
    fun download(id: String, target: File, checksum: String?): Boolean = open("GET", "/api/files/$id").answer {
        if (responseCode == 404) return@answer false
        check()
        val partial = File(target.path + ".part").apply { parentFile?.mkdirs() }
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream.use { input ->
            partial.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            }
        }
        val intact = checksum == null || digest.digest().joinToString("") { "%02x".format(it) } == checksum
        if (!intact || !partial.renameTo(target)) {
            partial.delete()
            return@answer false
        }
        true
    }

    internal inline fun <reified T> parse(text: String): T = try {
        json.decodeFromString<T>(text)
    } catch (_: SerializationException) {
        throw notALedger()
    }

    private fun notALedger() = SyncError("That address does not answer like an expenses server", SyncError.Kind.REFUSED)

    private fun send(method: String, path: String, body: String?): String = open(method, path).answer {
        if (body != null) {
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            if (body.length < WORTH_COMPRESSING) outputStream.use { it.write(body.toByteArray()) }
            else {
                setRequestProperty("Content-Encoding", "gzip")
                GZIPOutputStream(outputStream).use { it.write(body.toByteArray()) }
            }
        }
        check()
        if (responseCode != 204 && contentType?.startsWith("application/json") != true) throw notALedger()
        if (responseCode == 204) "" else inputStream.bufferedReader().use { it.readText() }
    }

    private fun open(method: String, path: String): HttpURLConnection = (URL(address + path).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 15_000
        readTimeout = 60_000
        instanceFollowRedirects = false // A redirect could carry the token to another server.
        token?.let { setRequestProperty("Authorization", "Bearer $it") }
    }

    private fun HttpURLConnection.check() {
        val code = responseCode
        if (code in 200..299) return
        val reason = runCatching {
            errorStream.bufferedReader().use { json.parseToJsonElement(it.readText()) as JsonObject }["error"]?.jsonPrimitive?.content
        }.getOrNull()
        throw when (code) {
            401 -> SyncError(reason ?: "This phone is not signed in", SyncError.Kind.SIGNED_OUT)
            409 -> SyncError(reason ?: "A change refers to something the server does not have", SyncError.Kind.MISSING_RECORD)
            429 -> SyncError("Too many attempts. Wait 15 minutes and try again.", SyncError.Kind.REFUSED)
            in 300..399, 404 -> notALedger()
            in 500..599 -> SyncError("The server is not available right now", SyncError.Kind.OFFLINE)
            else -> SyncError(reason ?: "The server answered with error $code", SyncError.Kind.REFUSED)
        }
    }

    private fun <T> HttpURLConnection.answer(block: HttpURLConnection.() -> T): T = try {
        block()
    } catch (error: javax.net.ssl.SSLException) {
        throw SyncError("The connection to the server is not secure: ${error.message}", SyncError.Kind.OFFLINE)
    } catch (_: IOException) {
        throw SyncError("The server could not be reached", SyncError.Kind.OFFLINE)
    } finally {
        disconnect()
    }

    companion object {
        const val PROTOCOL = 2
        private const val WORTH_COMPRESSING = 2_000

        /**
         * Turns what someone types, such as "expenses.example.com/", into an address. Only HTTPS is accepted, except
         * for this computer in debug builds. Returns null when it is not a usable address.
         */
        fun address(input: String, allowLocal: Boolean): String? {
            val text = input.trim().let { if ("://" in it) it else "https://$it" }
            val uri = runCatching { URI(text) }.getOrNull() ?: return null
            val host = uri.host?.lowercase() ?: return null
            if (uri.userInfo != null || uri.query != null || uri.fragment != null || uri.path !in listOf(null, "", "/")) return null
            val local = allowLocal && host in listOf("10.0.2.2", "localhost", "127.0.0.1")
            if (uri.scheme != "https" && !(uri.scheme == "http" && local)) return null
            if (!local && '.' !in host) return null
            return "${uri.scheme}://$host" + if (uri.port > 0) ":${uri.port}" else ""
        }
    }
}

/** One complete sync: sends local changes, collects the server's, stores them together, then exchanges files. */
class SyncClient(
    private val replica: SyncReplica,
    private val server: SyncServer,
    private val files: SyncFiles,
    private val clock: Clock,
    private val chunk: Int = 1_000,
    /** Told how many records have been sent or received so far, and of how many when that is known. */
    private val progress: (sent: Int, of: Int, received: Int) -> Unit = { _, _, _ -> },
    /** For tests: runs after sending and before receiving. */
    private val whileSyncing: () -> Unit = {},
) {
    /** [filesTooLarge] stay on this phone, because the server accepts none above [maxFileBytes]. */
    data class Result(val received: Int, val sent: Int, val filesReceived: Int, val filesNotSent: Int, val filesTooLarge: Int, val maxFileBytes: Long)

    fun sync(): Result {
        var offset = askServer()
        if (offset == null) {
            replica.startOver()
            offset = askServer() ?: throw SyncError("The server did not accept this phone's position", SyncError.Kind.REFUSED)
        }

        // Send first, so that whatever comes back already takes this device's changes into account.
        val (answers, upTo) = send(offset)
        whileSyncing()
        // What the server did not take comes back with the rest, and in the same order.
        val back = answers.mapTo(ArrayList()) { it.movedBy(-offset) }
        var received = 0
        var page = page(replica.cursor)
        // A download in parts brings this device close to the present; what is left then fits in one go.
        while (page.more || replica.download != null) {
            val part = download(page, back, upTo, offset)
            received += part.applied
            page = page(replica.cursor)
            if (part.skipped) break
        }
        if (!page.more) received += replica.receive(back + page.changes.map { it.movedBy(-offset) }, page.cursor, upTo).applied

        val refused = HashSet<String>()
        var wanted = page.wantedFiles
        while (wanted.any { it !in refused }) {
            wanted.filter { it !in refused }.forEach { id ->
                val file = files.local(id)
                if (file == null || !server.upload(id, file)) refused += id
            }
            wanted = if (wanted.size < FILES_ASKED) emptyList() else page(replica.cursor).wantedFiles
        }
        // Files that only another device has are not this phone's to send.
        val notSent = refused.count { files.local(it) != null }
        val downloaded = files.missing().count { file ->
            server.download(file.id, file.target, file.checksum).also { if (it) files.arrived(file) }
        }
        return Result(received, sentCount, downloaded, notSent, files.largerThan(maxFileBytes), maxFileBytes)
    }

    private var sentCount = 0
    private var maxFileBytes = Long.MAX_VALUE

    /** Sends everything changed here. Returns the server's versions of the records it did not take, and the last change sent. */
    private fun send(offset: Long): Pair<List<Change>, Long> {
        var tries = 0
        while (true) {
            val upTo = replica.latest
            val total = sentCount + replica.unsentCount(upTo)
            val answers = ArrayList<Change>()
            try {
                for (part in replica.unsent(upTo, chunk)) {
                    val refused = server.post<Push, Push>("/api/changes", Push(replica.read(part).map { it.movedBy(offset) })).changes
                    val back = refused.mapTo(HashSet()) { it.kind to it.id }
                    // A refused one stays unsent until the server's version is stored, in case that never happens.
                    replica.accepted(part.filterNot { it.kind to it.id in back })
                    answers += refused
                    sentCount += part.size
                    progress(sentCount, total, 0)
                }
                return answers to upTo
            } catch (error: SyncError) {
                if (error.kind != SyncError.Kind.MISSING_RECORD) throw error
                if (tries++ == 3) throw SyncError("Another device keeps changing the same records. Trying again later.", SyncError.Kind.OFFLINE)
                // Another device deleted a record that one made here uses. Receiving the deletion marks it to be sent again.
                val page = page(replica.cursor)
                if (page.more) download(page, ArrayList(), replica.sent, offset) else replica.receive(page.changes.map { it.movedBy(-offset) }, page.cursor, replica.sent)
            }
        }
    }

    /**
     * Takes many changes in, one kind of record at a time so that each comes after those it refers to. Every part is
     * stored at once, so an interrupted download goes on where it stopped and never holds the ledger in memory.
     * Takes from [back] the records it stores along the way.
     */
    private fun download(first: Page, back: MutableList<Change>, sentUpTo: Long, offset: Long): SyncReplica.Received {
        val steps = SyncReplica.DOWNLOAD_STEPS
        var at = replica.download ?: SyncReplica.Download(first.latest, 0, List(steps.size) { replica.cursor })
        val intake = replica.Intake(sentUpTo)
        var applied = 0

        fun store(changes: List<Change>, next: SyncReplica.Download) {
            val part = replica.receivePart(changes, next, intake)
            applied += part.applied
            at = next.copy(skipped = next.skipped || part.skipped)
            progress(sentCount, sentCount, applied)
        }

        fun run(step: Int) {
            val (kind, deleted) = steps[step]
            do {
                var page = page(at.places[step], "&kind=$kind" + if (deleted) "&deleted=1" else "")
                val changes = page.changes.toMutableList()
                // Categories refer to each other, so they are stored together. There are never many.
                while (page.more && kind == "category") page = page(page.cursor, "&kind=$kind" + if (deleted) "&deleted=1" else "").also { changes += it.changes }
                val mine = back.filter { it.kind == kind && (it.data == null) == deleted }
                back.removeAll(mine)
                val part = mine + changes.map { it.movedBy(-offset) }
                // Something may refer to a record that was added after its own step, so look there again first.
                if (step == at.step && intake.lacksSomethingFor(part)) for (earlier in 0 until step) run(earlier)
                store(part, at.at(step, page.cursor, now = if (step == at.step && !page.more) step + 1 else at.step))
            } while (page.more)
        }

        // When going on after an interruption, what came back since belongs to steps that may be done.
        for (step in 0 until at.step) if (back.any { it.kind == steps[step].first && (it.data == null) == steps[step].second }) run(step)
        while (at.step < steps.size) run(at.step)
        replica.finishDownload()
        return SyncReplica.Received(applied, at.skipped)
    }

    private fun page(after: Long, more: String = ""): Page = server.get("/api/changes?after=$after&limit=$chunk$more")

    /**
     * How far the server's clock is ahead of this phone's in milliseconds, or null when the server has fewer changes
     * than this phone has read, because it went back to a backup.
     */
    private fun askServer(): Long? {
        val asked = clock.now()
        val status = server.get<Status>("/api/status?after=${replica.cursor}")
        val answered = clock.now()
        if (status.protocol != SyncServer.PROTOCOL) throw SyncError("This app and the server have different versions. Update both.", SyncError.Kind.REFUSED)
        maxFileBytes = status.maxFileBytes
        if (status.reset) return null
        val time = Instant.parse(status.clock)
        return when {
            time < asked.minus(CLOCK_TOLERANCE) -> Duration.between(asked, time).toMillis()
            time > answered.plus(CLOCK_TOLERANCE) -> Duration.between(answered, time).toMillis()
            else -> 0
        }
    }

    /** Moves a change time between this phone's clock and the server's. Untouched defaults keep the oldest time. */
    private fun Change.movedBy(millis: Long): Change =
        if (millis == 0L || changedAt < "1971") this else copy(changedAt = Iso.instant(Instant.parse(changedAt).plusMillis(millis)))

    private companion object {
        const val FILES_ASKED = 200

        /** Clocks closer than this count as equal. */
        val CLOCK_TOLERANCE: Duration = Duration.ofSeconds(5)
    }
}

/** Where attachments are kept on this device. */
interface SyncFiles {
    data class Missing(val id: String, val target: File, val checksum: String?)

    /** This device's copy, if it has one. */
    fun local(id: String): File?

    /** How many attachments added on this device are larger than this. */
    fun largerThan(bytes: Long): Int

    /** Attachments whose file is not here yet. */
    fun missing(): List<Missing>
    fun arrived(file: Missing)
}
