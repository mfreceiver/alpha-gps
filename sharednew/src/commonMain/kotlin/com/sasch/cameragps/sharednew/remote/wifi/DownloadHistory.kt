package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.flow.StateFlow

/** App-scoped control surface for the optional local download history. */
interface DownloadHistoryControl {
    val enabled: StateFlow<Boolean>
    suspend fun setEnabled(value: Boolean)
    suspend fun clear()
}

internal interface DownloadHistory : DownloadHistoryControl {
    val revision: StateFlow<Long>
    suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity>
    suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long = revision.value)
}
