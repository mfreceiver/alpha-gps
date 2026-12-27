package com.sasch.cameragps.sharednew.remote.wifi

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.CancellationSignal
import android.net.Uri
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Private, bounded records. The only persisted values are opaque identity digests and gallery row IDs. */
internal class AndroidDownloadHistory private constructor(
    context: Context,
    private val findMedia: (Set<Long>, CancellationSignal) -> Map<Long, String>,
    private val onIndexQuery: () -> Unit,
) : DownloadHistory {
    override val mediaChanges = callbackFlow {
        val resolver = context.applicationContext.contentResolver
        val wake = Channel<Unit>(Channel.CONFLATED)
        val guard = Any()
        var pending: MutableSet<Long>? = mutableSetOf()
        fun changed(id: Long?) {
            synchronized(guard) {
                if (id == null) pending = null else pending?.let { ids ->
                    ids.add(id)
                    if (ids.size > 256) pending = null
                }
            }
            wake.trySend(Unit)
        }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { changed(null) }
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                val parts = uri?.pathSegments
                val id = if (uri?.authority == MediaStore.AUTHORITY && parts?.size == 4 &&
                    parts[1] == "images" && parts[2] == "media") parts[3].toLongOrNull()?.takeIf { it >= 0 } else null
                changed(id)
            }
        }
        val closed = AtomicBoolean(false)
        val registrationStarted = registrationBusy.compareAndSet(false, true)
        if (!registrationStarted) {
            close(IllegalStateException("Media observer registration busy"))
        } else {
            registrationExecutor.execute {
                try {
                    resolver.registerContentObserver(Uri.parse("content://${MediaStore.AUTHORITY}"), true, observer)
                    if (closed.get()) resolver.unregisterContentObserver(observer) else trySend(null)
                } catch (error: Exception) {
                    close(error)
                } finally {
                    registrationBusy.set(false)
                }
            }
        }
        launch {
            for (ignored in wake) {
                val batch = synchronized(guard) { pending.also { pending = mutableSetOf() } }
                if (batch == null) send(null) else batch.forEach { send(it) }
            }
        }
        awaitClose {
            closed.set(true)
            if (registrationStarted) registrationExecutor.execute { runCatching { resolver.unregisterContentObserver(observer) } }
            wake.close()
        }
    }
    constructor(context: Context) : this(context, { ids, signal -> queryMedia(context.applicationContext, ids, signal, MediaStore.getExternalVolumeNames(context) + MediaStore.VOLUME_EXTERNAL_PRIMARY) }, {})

    internal constructor(context: Context, volumes: Set<String>) :
        this(context, { ids, signal -> queryMedia(context.applicationContext, ids, signal, volumes) }, {})

    constructor(context: Context, findExisting: (Set<Long>) -> Set<Long>) :
        this(context, { ids, _ -> findExisting(ids).associateWith { it.toString() } }, {})

    internal constructor(context: Context, onIndexQuery: () -> Unit, findExisting: (Set<Long>) -> Set<Long>) :
        this(context, { ids, _ -> findExisting(ids).associateWith { it.toString() } }, onIndexQuery)
    private val preferences = context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE)
    private val database by lazy { openDatabase(context.applicationContext) }

    private val lock = Mutex()
    private var recordGeneration = 0L
    private val mutableEnabled = MutableStateFlow(preferences.getBoolean(ENABLED, false))
    override val enabled = mutableEnabled.asStateFlow()
    private val mutableRevision = MutableStateFlow(0L)
    /** Changes when previously restored results must be discarded. */
    override val revision = mutableRevision.asStateFlow()

    override suspend fun setEnabled(value: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!value) {
                database.delete("history", null, null)
                // Invalidate even if persisting the switch fails after the delete succeeded.
                mutableRevision.value++
            }
            check(preferences.edit().putBoolean(ENABLED, value).commit())
            mutableEnabled.value = value
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        lock.withLock {
            database.delete("history", null, null)
            mutableRevision.value++
            Unit
        }
    }

    // A provider can ignore cancellation forever. The single physical query slot stays occupied
    // until it returns. Initial matching and recording fail closed after a short wait;
    // revalidation waits cancellably so temporary contention does not erase valid markers.
    private suspend fun lookupMedia(ids: Set<Long>, waitForSlot: Boolean = false): Map<Long, String> {
        var ownsPermit = false
        try {
            if (waitForSlot) {
                queryPermit.acquire()
                ownsPermit = true
            } else if (withTimeoutOrNull(250) {
                    queryPermit.acquire()
                    ownsPermit = true
                    true
                } != true) return emptyMap()
            return suspendCancellableCoroutine { continuation ->
                val signal = CancellationSignal()
                continuation.invokeOnCancellation {
                    if (cancellationBusy.compareAndSet(false, true)) cancellationExecutor.execute {
                        try { signal.cancel() } finally { cancellationBusy.set(false) }
                    }
                }
                queryExecutor.execute {
                    val result = runCatching { findMedia(ids, signal) }
                    queryPermit.release()
                    continuation.resumeWith(result)
                }
                ownsPermit = false // The worker owns the permit until the physical query ends.
            }
        } finally {
            if (ownsPermit) queryPermit.release()
        }
    }

    override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) = withContext(Dispatchers.IO) {
        if (mediaId < 0 || !mutableEnabled.value || mutableRevision.value != expectedRevision) return@withContext
        val mediaDigest = try { withTimeoutOrNull(2_000) { lookupMedia(setOf(mediaId))[mediaId] } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        if (mediaDigest == null) return@withContext
        lock.withLock {
            currentCoroutineContext().ensureActive()
            if (!mutableEnabled.value || mutableRevision.value != expectedRevision) return@withLock
            val db = database
            db.beginTransaction()
            try {
                val key = digest(identity)
                db.delete("history", "digest = ?", arrayOf(key))
                db.execSQL("INSERT INTO history(digest, media_id, media_digest) VALUES (?, ?, ?)", arrayOf<Any>(key, mediaId, mediaDigest))
                db.execSQL("DELETE FROM history WHERE seq = (SELECT seq FROM history ORDER BY seq LIMIT 1) AND (SELECT count FROM metadata) > $LIMIT")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            recordGeneration++
        }
    }

    override suspend fun snapshot(identities: Set<WifiDownloadHistoryIdentity>): Map<WifiDownloadHistoryIdentity, MediaFingerprint?> =
        withContext(Dispatchers.IO) {
            val revisionAtStart: Long
            val recordsAtStart: Long
            val candidates = lock.withLock {
                if (!mutableEnabled.value || identities.isEmpty()) return@withContext emptyMap()
                revisionAtStart = mutableRevision.value
                recordsAtStart = recordGeneration
                val index = HashMap<String, Pair<Long, String>>()
                onIndexQuery()
                database.rawQuery("SELECT digest, media_id, media_digest FROM history", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        if (!cursor.isNull(2)) index[cursor.getString(0)] = cursor.getLong(1) to cursor.getString(2)
                    }
                }
                val result = ArrayList<Pair<WifiDownloadHistoryIdentity, Pair<Long, String>>>()
                identities.forEachIndexed { position, identity ->
                    if (position % 64 == 0) currentCoroutineContext().ensureActive()
                    index[digest(identity)]?.let { result.add(identity to it) }
                }
                result
            }
            currentCoroutineContext().ensureActive()
            if (candidates.isEmpty()) return@withContext emptyMap()
            val present = try { lookupMedia(candidates.map { it.second.first }.toSet()) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { return@withContext emptyMap() }
            val unchanged = lock.withLock {
                mutableEnabled.value && mutableRevision.value == revisionAtStart && recordGeneration == recordsAtStart
            }
            if (!unchanged) return@withContext emptyMap()
            candidates.filter { present[it.second.first] == it.second.second }.associate { it.first to MediaFingerprint(it.second.first, it.second.second) }
        }

    override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> = snapshot(identities).keys

    override suspend fun revalidate(records: Map<WifiDownloadHistoryIdentity, MediaFingerprint?>): Set<WifiDownloadHistoryIdentity> =
        withContext(Dispatchers.IO) {
            if (!mutableEnabled.value || records.isEmpty()) return@withContext emptySet()
            val revisionAtStart = mutableRevision.value
            val present = lookupMedia(records.values.mapNotNull { it?.id }.toSet(), waitForSlot = true)
            if (!mutableEnabled.value || mutableRevision.value != revisionAtStart) return@withContext emptySet()
            records.filterValues { it != null && present[it.id] == it.digest }.keys
        }

    private companion object {
        const val ENABLED = "enabled"
        const val LIMIT = 10_000
        val registrationBusy = AtomicBoolean(false)
        val registrationExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "AlphaHistoryObserver").apply { isDaemon = true } }
        val queryPermit = Semaphore(1)
        val cancellationBusy = AtomicBoolean(false)
        val cancellationExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "AlphaHistoryCancel").apply { isDaemon = true } }
        val queryExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "AlphaHistoryQuery").apply { isDaemon = true } }

        fun digest(identity: WifiDownloadHistoryIdentity): String {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { data ->
                fun field(value: String) { val encoded = value.toByteArray(Charsets.UTF_8); data.writeInt(encoded.size); data.write(encoded) }
                data.writeInt(1)
                field(identity.camera)
                data.writeInt(identity.media.size)
                identity.media.forEach { data.writeByte(it.toInt()) }
                data.writeInt(identity.slot)
                data.writeLong(identity.handle)
                field(identity.filename)
                data.writeLong(identity.size)
                field(identity.mimeType)
                field(identity.capturedAt)
                data.writeLong(identity.created)
                data.writeLong(identity.modified)
                field(identity.format.name)
            }
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            val hex = "0123456789abcdef"
            return buildString(hash.size * 2) {
                hash.forEach { byte -> val value = byte.toInt() and 255; append(hex[value ushr 4]); append(hex[value and 15]) }
            }
        }

        fun openDatabase(context: Context): SQLiteDatabase {
            val db = SQLiteDatabase.openOrCreateDatabase(context.noBackupFilesDir.resolve("wifi_download_history.db"), null)
            db.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
            db.execSQL("CREATE TABLE IF NOT EXISTS history (seq INTEGER PRIMARY KEY AUTOINCREMENT, digest TEXT NOT NULL UNIQUE, media_id INTEGER NOT NULL)")
            val hasDigest = db.rawQuery("PRAGMA table_info(history)", null).use { cursor ->
                var found = false
                while (cursor.moveToNext()) if (cursor.getString(1) == "media_digest") found = true
                found
            }
            if (!hasDigest) db.execSQL("ALTER TABLE history ADD COLUMN media_digest TEXT")
            db.execSQL("CREATE TABLE IF NOT EXISTS metadata (count INTEGER NOT NULL)")
            db.execSQL("INSERT INTO metadata SELECT 0 WHERE NOT EXISTS (SELECT 1 FROM metadata)")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS history_insert AFTER INSERT ON history BEGIN UPDATE metadata SET count = count + 1; END")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS history_delete AFTER DELETE ON history BEGIN UPDATE metadata SET count = count - 1; END")
            return db
        }

        fun queryMedia(context: Context, ids: Set<Long>, signal: CancellationSignal, volumes: Set<String>): Map<Long, String> {
            fun version(volume: String): String? = try {
                MediaStore.getVersion(context, volume).takeIf { it.isNotBlank() }
            } catch (_: Exception) { null }
            val before = volumes.associateWith(::version)
            data class Row(val id: Long, val volume: String, val generation: Long, val size: Long, val mime: String)
            val rows = mutableListOf<Row>()
            ids.chunked(500).forEach { chunk ->
                val selection = "${MediaStore.MediaColumns._ID} IN (${chunk.joinToString(",") { "?" }}) AND ${MediaStore.MediaColumns.IS_PENDING} = 0 AND ${MediaStore.MediaColumns.IS_TRASHED} = 0"
                val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME,
                    MediaStore.MediaColumns.GENERATION_ADDED, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.MIME_TYPE)
                val cursor = checkNotNull(context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    columns, selection, chunk.map(Long::toString).toTypedArray(), null, signal))
                cursor.use {
                    while (it.moveToNext()) {
                        if ((0..4).any(it::isNull)) continue
                        val volume = it.getString(1)
                        val generation = it.getLong(2)
                        val size = it.getLong(3)
                        val mime = it.getString(4)
                        if (volume.isNullOrBlank() || generation <= 0 || size <= 0 || mime.isNullOrBlank()) continue
                        rows.add(Row(it.getLong(0), volume, generation, size, mime))
                    }
                }
            }
            val stable = rows.map { it.volume }.toSet().associateWith { volume ->
                val initial = before[volume]
                if (initial != null && version(volume) == initial) initial else null
            }
            return buildMap {
                rows.forEach { row ->
                    val version = stable[row.volume] ?: return@forEach
                    val bytes = ByteArrayOutputStream()
                    DataOutputStream(bytes).use { data ->
                        data.writeUTF(row.volume); data.writeUTF(version); data.writeLong(row.generation); data.writeLong(row.size); data.writeUTF(row.mime)
                    }
                    put(row.id, MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()).joinToString("") { b -> "%02x".format(b) })
                }
            }
        }
    }
}

/** Create once for the application and share with the Wi-Fi controller. */
fun createAndroidDownloadHistory(context: Context): DownloadHistoryControl = AndroidDownloadHistory(context.applicationContext)
