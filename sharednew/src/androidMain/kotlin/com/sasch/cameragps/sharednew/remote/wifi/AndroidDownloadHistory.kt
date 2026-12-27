package com.sasch.cameragps.sharednew.remote.wifi

import android.content.Context
import android.content.SharedPreferences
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
    private val preferences: SharedPreferences,
    private val findExisting: (Set<Long>) -> Set<Long>,
) : DownloadHistory {
    constructor(context: Context) : this(
        context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE),
        { ids -> queryExisting(context.applicationContext, ids) },
    )

    private val lock = Mutex()
    private val mutableEnabled = MutableStateFlow(preferences.getBoolean(ENABLED, false))
    override val enabled = mutableEnabled.asStateFlow()
    private val mutableRevision = MutableStateFlow(0L)
    /** Changes when previously restored results must be discarded. */
    override val revision = mutableRevision.asStateFlow()

    override suspend fun setEnabled(value: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            val edit = preferences.edit().putBoolean(ENABLED, value)
            if (!value) preferences.all.keys.filter { it.startsWith(PREFIX) }.forEach(edit::remove)
            check(edit.commit())
            mutableEnabled.value = value
            if (!value) mutableRevision.value++
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        lock.withLock {
            val edit = preferences.edit()
            preferences.all.keys.filter { it.startsWith(PREFIX) }.forEach(edit::remove)
            check(edit.commit())
            mutableRevision.value++
            Unit
        }
    }

    override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long) = withContext(Dispatchers.IO) {
        if (mediaId < 0) return@withContext
        lock.withLock {
            if (!mutableEnabled.value) return@withLock
            val key = PREFIX + digest(identity)
            val entries = preferences.all.filterKeys { it.startsWith(PREFIX) }.toList()
            val next = (entries.mapNotNull { (_, value) -> (value as? String)?.substringBefore(':')?.toLongOrNull() }
                .maxOrNull() ?: 0L) + 1
            val edit = preferences.edit().putString(key, "$next:$mediaId")
            entries.filter { it.first != key }.sortedBy { (_, value) ->
                (value as? String)?.substringBefore(':')?.toLongOrNull() ?: Long.MIN_VALUE
            }.take((entries.count { it.first != key } + 1 - LIMIT).coerceAtLeast(0))
                .forEach { edit.remove(it.first) }
            check(edit.commit())
        }
    }

    override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (!mutableEnabled.value || identities.isEmpty()) return@withLock emptySet()
                val candidates = identities.mapNotNull { identity ->
                    val value = preferences.getString(PREFIX + digest(identity), null)
                    value?.substringAfter(':', "")?.toLongOrNull()?.takeIf { it >= 0 }?.let { identity to it }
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
            return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }

        fun queryExisting(context: Context, ids: Set<Long>): Set<Long> = buildSet {
            ids.chunked(500).forEach { chunk ->
                val selection = "${MediaStore.MediaColumns._ID} IN (${chunk.joinToString(",") { "?" }})"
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
