package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** App-scoped control surface for the optional local download history. */
interface DownloadHistoryControl {
    val enabled: StateFlow<Boolean>
    suspend fun setEnabled(value: Boolean)
    suspend fun clear()
}

internal interface DownloadHistory : DownloadHistoryControl {
    val revision: StateFlow<Long>
    /** First emission confirms registration; later emissions request revalidation of restored markers. */
    val mediaChanges: Flow<Long?> get() = flowOf(null)
    suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity>
    suspend fun snapshot(identities: Set<WifiDownloadHistoryIdentity>): Map<WifiDownloadHistoryIdentity, MediaFingerprint?> =
        existing(identities).associateWith { null }
    suspend fun revalidate(records: Map<WifiDownloadHistoryIdentity, MediaFingerprint?>): Set<WifiDownloadHistoryIdentity> =
        existing(records.keys)
    suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long = revision.value)
}

internal data class MediaFingerprint(val id: Long, val digest: String)
