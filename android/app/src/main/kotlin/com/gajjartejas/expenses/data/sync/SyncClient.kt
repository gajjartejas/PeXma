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
private data class Status(val protocol: Int, val clock: String, val reset: Boolean)

@Serializable
private data class Push(val changes: List<Change>)

@Serializable
private data class Page(val changes: List<Change>, val cursor: Long, val more: Boolean, val wantedFiles: List<String>)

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
            outputStream.use { it.write(body.toByteArray()) }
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
        const val PROTOCOL = 1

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
    private val chunk: Int = 200,
    /** For tests: runs after sending and before receiving. */
    private val whileSyncing: () -> Unit = {},
) {
    data class Result(val received: Int, val sent: Int, val filesReceived: Int, val filesNotSent: Int)

    fun sync(): Result {
        var offset = askServer()
        if (offset == null) {
            replica.startOver()
            offset = askServer() ?: throw SyncError("The server did not accept this phone's position", SyncError.Kind.REFUSED)
        }

        // Send first, so that whatever comes back already takes this device's changes into account.
        var outgoing = replica.unsent()
        var answers = trySending(outgoing, offset)
        var tries = 0
        while (answers == null) {
            if (tries++ == 3) throw SyncError("Another device keeps changing the same records. Trying again later.", SyncError.Kind.OFFLINE)
            // Another device deleted a record that one made here uses. Receiving the deletion marks it to be sent again.
            val pages = collect()
            replica.receive(pages.changes.map { it.movedBy(-offset) }, pages.last.cursor, replica.sent)
            outgoing = replica.unsent()
            answers = trySending(outgoing, offset)
        }
        val incoming = ArrayList(answers)
        whileSyncing()
        val pages = collect()
        incoming += pages.changes
        val page = pages.last
        val sentUpTo = outgoing.maxOfOrNull { it.seq } ?: replica.sent
        val received = replica.receive(incoming.map { it.movedBy(-offset) }, page.cursor, sentUpTo)

        val refused = HashSet<String>()
        var wanted = page.wantedFiles
        while (wanted.any { it !in refused }) {
            wanted.filter { it !in refused }.forEach { id ->
                val file = files.local(id)
                if (file == null || !server.upload(id, file)) refused += id
            }
            wanted = if (wanted.size < FILES_ASKED) emptyList() else page(page.cursor).wantedFiles
        }
        // Files that only another device has are not this phone's to send.
        val notSent = refused.count { files.local(it) != null }
        val downloaded = files.missing().count { file ->
            server.download(file.id, file.target, file.checksum).also { if (it) files.arrived(file) }
        }
        return Result(received, outgoing.size, downloaded, notSent)
    }

    /** Sends changes in parts. Returns the server's versions of those it did not take, or null when one needs a record the server lost. */
    private fun trySending(changes: List<SyncReplica.Unsent>, offset: Long): List<Change>? = try {
        changes.chunked(chunk).flatMap { part ->
            server.post<Push, Push>("/api/changes", Push(part.map { replica.read(it).movedBy(offset) })).changes
        }
    } catch (error: SyncError) {
        if (error.kind == SyncError.Kind.MISSING_RECORD) null else throw error
    }

    private class Pages(val changes: List<Change>, val last: Page)

    /** Everything the server has that this device has not read. */
    private fun collect(): Pages {
        val changes = ArrayList<Change>()
        var page = page(replica.cursor)
        changes += page.changes
        while (page.more) {
            page = page(page.cursor)
            changes += page.changes
        }
        return Pages(changes, page)
    }

    private fun page(after: Long): Page = server.get("/api/changes?after=$after")

    /**
     * How far the server's clock is ahead of this phone's in milliseconds, or null when the server has fewer changes
     * than this phone has read, because it went back to a backup.
     */
    private fun askServer(): Long? {
        val asked = clock.now()
        val status = server.get<Status>("/api/status?after=${replica.cursor}")
        val answered = clock.now()
        if (status.protocol != SyncServer.PROTOCOL) throw SyncError("This app and the server have different versions. Update both.", SyncError.Kind.REFUSED)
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

    /** Attachments whose file is not here yet. */
    fun missing(): List<Missing>
    fun arrived(file: Missing)
}
