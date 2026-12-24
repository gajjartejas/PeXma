package com.gajjartejas.expenses.data.sync

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.cash.sqldelight.db.SqlDriver
import com.gajjartejas.expenses.BuildConfig
import com.gajjartejas.expenses.ExpensesApp
import com.gajjartejas.expenses.core.time.Clock
import com.gajjartejas.expenses.core.time.Iso
import com.gajjartejas.expenses.data.AttachmentStore
import com.gajjartejas.expenses.data.LedgerRepository
import com.gajjartejas.expenses.db.LedgerDb
import java.io.File
import java.security.KeyStore
import java.text.NumberFormat
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val Context.syncStore by preferencesDataStore(name = "sync")

/** The server this phone syncs with, and how the last sync went. */
data class SyncConnection(val server: String, val lastSync: Instant?, val problem: String?, val signedOut: Boolean)

/**
 * Keeps this phone and the server the same: when the app opens, a few seconds after each save, hourly in the
 * background, and on request. The phone always works offline, and whatever could not be sent goes with the next sync.
 */
class SyncManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val ledger: LedgerRepository,
    private val db: LedgerDb,
    driver: SqlDriver,
    private val store: AttachmentStore,
    private val clock: Clock,
) {
    private object Keys {
        val server = stringPreferencesKey("server")
        val token = stringPreferencesKey("token")
        val lastSync = stringPreferencesKey("last_sync")
        val problem = stringPreferencesKey("problem")
        val signedOut = stringPreferencesKey("signed_out")
    }

    /** Null until loaded. An empty server means this phone is not connected. */
    val connection: StateFlow<SyncConnection?> = context.syncStore.data.map { stored ->
        SyncConnection(
            stored[Keys.server].orEmpty(), stored[Keys.lastSync]?.let(Iso::parseInstant), stored[Keys.problem], stored[Keys.signedOut] != null,
        )
    }.stateIn(scope, SharingStarted.Eagerly, null)

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** What a long sync is doing, such as “Sent 1,200 of 4,300 records”. Null when there is nothing worth telling. */
    private val _progress = MutableStateFlow<String?>(null)
    val progress: StateFlow<String?> = _progress.asStateFlow()
    private val lock = Mutex()
    val replica = SyncReplica(db, driver)

    private val files = object : SyncFiles {
        /** Paths come from the server, so only the names this app gives its own files are accepted. */
        private fun file(path: String): File? = path.takeIf(OWN_FILE::matches)?.let(store::file)

        override fun local(id: String) = db.syncQueries.attachmentFile(id).executeAsOneOrNull()?.let { file(it.local_path) }?.takeIf(File::exists)

        override fun largerThan(bytes: Long) = db.syncQueries.largeFiles(bytes).executeAsList().count { file(it)?.exists() == true }

        override fun missing() = db.syncQueries.attachmentFiles().executeAsList().mapNotNull { record ->
            file(record.local_path)?.takeUnless(File::exists)?.let { SyncFiles.Missing(record.id, it, record.checksum) }
        }

        override fun arrived(file: SyncFiles.Missing) {
            if (db.syncQueries.attachmentFile(file.id).executeAsOneOrNull()?.thumbnail_path != null) store.makeThumbnail(file.target, file.id)
        }
    }

    init {
        scope.launch { ledger.saved.collect { if (isConnected()) SyncWorker.soon(context) } }
    }

    private suspend fun isConnected() = context.syncStore.data.first().let { it[Keys.server] != null && it[Keys.signedOut] == null }

    /** Signs this phone in and starts syncing. The password is used once and never stored. */
    suspend fun connect(address: String, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val server = SyncServer.address(address, BuildConfig.DEBUG)
                ?: throw SyncError("Enter an address such as expenses.example.com", SyncError.Kind.REFUSED)
            val token = SyncServer(server, null).signIn(password, "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            lock.withLock {
                replica.startOver()
                context.syncStore.edit {
                    it.clear()
                    it[Keys.server] = server
                    it[Keys.token] = TokenCipher.encrypt(token)
                }
            }
            SyncWorker.hourly(context)
            scope.launch { sync() }
            Unit
        }
    }

    /** Stops syncing. Everything already on this phone and on the server stays. */
    suspend fun disconnect() = withContext(Dispatchers.IO) {
        SyncWorker.cancel(context)
        lock.withLock {
            val stored = context.syncStore.data.first()
            val token = stored[Keys.token]?.let(TokenCipher::decrypt)
            context.syncStore.edit { it.clear() }
            // If this fails the phone can still be removed on the server's Devices page.
            if (token != null) runCatching { SyncServer(stored[Keys.server].orEmpty(), token).signOut() }
        }
    }

    fun onAppOpened() {
        scope.launch { if (isConnected()) sync() }
    }

    /** Returns null when it worked, or what went wrong. */
    suspend fun sync(): SyncError? = withContext(Dispatchers.IO) {
        val job = coroutineContext
        lock.withLock {
            if (!isConnected()) return@withContext null
            val stored = context.syncStore.data.first()
            _running.value = true
            try {
                val token = stored[Keys.token]?.let(TokenCipher::decrypt)
                    ?: throw SyncError("Sign in again to keep syncing", SyncError.Kind.SIGNED_OUT)
                val result = SyncClient(replica, SyncServer(stored[Keys.server].orEmpty(), token), files, clock, progress = { sent, of, received ->
                    tell(sent, of, received)
                    job.ensureActive() // Android allows background work ten minutes. A longer sync goes on the next time.
                }).sync()
                if (result.received + result.filesReceived > 0) ledger.refresh()
                context.syncStore.edit {
                    it[Keys.lastSync] = Iso.instant(clock.now())
                    val n = result.filesTooLarge
                    val problem = when {
                        n > 0 -> "${if (n == 1) "1 file is" else "$n files are"} larger than the ${result.maxFileBytes shr 20} MB your server accepts, so ${if (n == 1) "it stays" else "they stay"} on this phone only."
                        result.filesNotSent > 0 -> "Some files did not reach the server. They are sent again with the next sync."
                        else -> null
                    }
                    if (problem == null) it.remove(Keys.problem) else it[Keys.problem] = problem
                }
                null
            } catch (failure: Exception) {
                ledger.refresh() // Part of the server's changes may be stored already.
                if (failure is CancellationException) throw failure
                val error = failure as? SyncError ?: SyncError("Sync stopped because of an unexpected problem: ${failure.message}", SyncError.Kind.REFUSED)
                context.syncStore.edit {
                    if (error.kind == SyncError.Kind.SIGNED_OUT) it[Keys.signedOut] = "1"
                    it[Keys.problem] = if (error.kind == SyncError.Kind.SIGNED_OUT) "This phone no longer has access. Sign in again to keep syncing." else error.message.orEmpty()
                }
                error
            } finally {
                _running.value = false
                _progress.value = null
            }
        }
    }

    private fun tell(sent: Int, of: Int, received: Int) {
        fun count(n: Int) = NumberFormat.getIntegerInstance().format(n)
        _progress.value = when {
            received > WORTH_TELLING -> "Received ${count(received)} records"
            of > WORTH_TELLING -> "Sent ${count(sent)} of ${count(of)} records"
            else -> null
        }
    }

    private companion object {
        const val WORTH_TELLING = 500
        val OWN_FILE = Regex("attachments/[0-9a-f-]{36}\\.[A-Za-z0-9]{1,10}")
    }
}

/** Runs a sync when the phone is online, and retries with growing pauses while the server cannot be reached. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? ExpensesApp ?: return Result.success()
        return if (app.container.sync.sync()?.kind == SyncError.Kind.OFFLINE) Result.retry() else Result.success()
    }

    companion object {
        private const val SOON = "sync-soon"
        private const val HOURLY = "sync-hourly"
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** A few seconds after the last of several saves, or once the phone is online again. */
        fun soon(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).setInitialDelay(3, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, request)
        }

        fun hourly(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS).setConstraints(online).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(HOURLY, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).run { cancelUniqueWork(SOON); cancelUniqueWork(HOURLY) }
        }
    }
}

/** Encrypts the server token with a key that never leaves this phone's Android Keystore. */
private object TokenCipher {
    private const val ALIAS = "sync-token"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
        }.generateKey()
    }

    fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    /** Null when the key is gone, for example after the app was moved to another phone. */
    fun decrypt(text: String): String? = runCatching {
        val bytes = Base64.decode(text, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
        String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES))
    }.getOrNull()
}
