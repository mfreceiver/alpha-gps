package com.sasch.cameragps.sharednew.remote.wifi

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/** Private, bounded records. The only persisted values are opaque identity digests and gallery row IDs. */
internal class AndroidDownloadHistory(
    context: Context,
    private val findExisting: (Set<Long>) -> Set<Long> = { ids -> queryExisting(context.applicationContext, ids) },
) : DownloadHistory {
    private val preferences = context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE)
    private val database by lazy { openDatabase(context.applicationContext) }

    private val lock = Mutex()
    private val mutableEnabled = MutableStateFlow(preferences.getBoolean(ENABLED, false))
    override val enabled = mutableEnabled.asStateFlow()
    private val mutableRevision = MutableStateFlow(0L)
    /** Changes when previously restored results must be discarded. */
    override val revision = mutableRevision.asStateFlow()

    override suspend fun setEnabled(value: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!value) database.delete("history", null, null)
            check(preferences.edit().putBoolean(ENABLED, value).commit())
            mutableEnabled.value = value
            if (!value) mutableRevision.value++
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        lock.withLock {
            database.delete("history", null, null)
            mutableRevision.value++
            Unit
        }
    }

    override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long) = withContext(Dispatchers.IO) {
        if (mediaId < 0) return@withContext
        lock.withLock {
            if (!mutableEnabled.value) return@withLock
            val db = database
            db.beginTransaction()
            try {
                val key = digest(identity)
                db.delete("history", "digest = ?", arrayOf(key))
                db.execSQL("INSERT INTO history(digest, media_id) VALUES (?, ?)", arrayOf<Any>(key, mediaId))
                db.execSQL("DELETE FROM history WHERE seq = (SELECT seq FROM history ORDER BY seq LIMIT 1) AND (SELECT count FROM metadata) > $LIMIT")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (!mutableEnabled.value || identities.isEmpty()) return@withLock emptySet()
                val candidates = identities.mapNotNull { identity ->
                    database.rawQuery("SELECT media_id FROM history WHERE digest = ?", arrayOf(digest(identity))).use { cursor ->
                        if (cursor.moveToFirst()) identity to cursor.getLong(0) else null
                    }
                }
                if (candidates.isEmpty()) return@withLock emptySet()
                val present = try { findExisting(candidates.map { it.second }.toSet()) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { return@withLock emptySet() }
                candidates.filter { it.second in present }.mapTo(mutableSetOf()) { it.first }
            }
        }

    private companion object {
        const val ENABLED = "enabled"
        const val PREFIX = "h_"
        const val LIMIT = 10_000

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
            db.execSQL("CREATE TABLE IF NOT EXISTS metadata (count INTEGER NOT NULL, migrated INTEGER NOT NULL)")
            db.execSQL("INSERT INTO metadata SELECT 0, 0 WHERE NOT EXISTS (SELECT 1 FROM metadata)")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS history_insert AFTER INSERT ON history BEGIN UPDATE metadata SET count = count + 1; END")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS history_delete AFTER DELETE ON history BEGIN UPDATE metadata SET count = count - 1; END")
            val preferences = context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE)
            val legacy = preferences.all.filterKeys { it.startsWith(PREFIX) }
            if (legacy.isNotEmpty()) {
                db.beginTransaction()
                try {
                    val migrated = db.rawQuery("SELECT migrated FROM metadata", null).use { it.moveToFirst(); it.getInt(0) != 0 }
                    if (!migrated && preferences.getBoolean(ENABLED, false)) {
                        legacy.mapNotNull { (key, value) ->
                            val parts = (value as? String)?.split(':') ?: return@mapNotNull null
                            val order = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
                            val id = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
                            Triple(key.removePrefix(PREFIX), order, id)
                        }.sortedBy { it.second }.takeLast(LIMIT).forEach { (key, _, id) ->
                            db.execSQL("INSERT OR IGNORE INTO history(digest, media_id) VALUES (?, ?)", arrayOf<Any>(key, id))
                        }
                    }
                    db.execSQL("UPDATE metadata SET migrated = 1")
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                val edit = preferences.edit()
                legacy.keys.forEach(edit::remove)
                check(edit.commit())
            }
            return db
        }

        fun queryExisting(context: Context, ids: Set<Long>): Set<Long> = buildSet {
            ids.chunked(500).forEach { chunk ->
                val selection = "${MediaStore.MediaColumns._ID} IN (${chunk.joinToString(",") { "?" }}) AND ${MediaStore.MediaColumns.IS_PENDING} = 0 AND ${MediaStore.MediaColumns.IS_TRASHED} = 0"
                val cursor = checkNotNull(context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID), selection, chunk.map(Long::toString).toTypedArray(), null,
                ))
                cursor.use { while (it.moveToNext()) add(it.getLong(0)) }
            }
        }
    }
}

/** Create once for the application and share with the Wi-Fi controller. */
fun createAndroidDownloadHistory(context: Context): DownloadHistoryControl = AndroidDownloadHistory(context.applicationContext)
