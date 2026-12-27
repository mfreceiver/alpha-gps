package com.sasch.cameragps.sharednew.remote.wifi

import androidx.compose.ui.graphics.ImageBitmap
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.ui.remote.WifiRemoteViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Browsing the camera's photos and downloading them. */
@OptIn(ExperimentalCoroutinesApi::class)
class WifiRemoteDownloadTest : WifiLoggingTest() {
    @Test
    fun failedRevalidationRemovesAffectedRestoredMarker() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val changes = MutableSharedFlow<Long?>(extraBufferCapacity = 1)
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges = changes.onStart { emit(null) }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>) = identities
            override suspend fun snapshot(identities: Set<WifiDownloadHistoryIdentity>) = mapOf(identity to MediaFingerprint(10, "one"))
            override suspend fun revalidate(records: Map<WifiDownloadHistoryIdentity, MediaFingerprint?>): Set<WifiDownloadHistoryIdentity> = error("query failed")
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> =
                { mapOf(originalFile(1L) to identity) }
        }
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {},
            downloadHistory = history, historyDispatcher = dispatcher, historyTimeoutDispatcher = dispatcher)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        assertEquals(setOf(originalFile(1L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        changes.emit(10L)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun hungRevalidationRemovesOnlyAffectedRestoredMarkersAndProcessesLaterChanges() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val first = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val second = first.copy(handle = 2L)
        val changes = MutableSharedFlow<Long?>(extraBufferCapacity = 4)
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges = changes.onStart { emit(null) }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>) = identities
            override suspend fun snapshot(identities: Set<WifiDownloadHistoryIdentity>) =
                mapOf(first to MediaFingerprint(10, "one"), second to MediaFingerprint(20, "two"))
            override suspend fun revalidate(records: Map<WifiDownloadHistoryIdentity, MediaFingerprint?>): Set<WifiDownloadHistoryIdentity> {
                if (first in records) {
                    entered.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    return records.keys
                }
                return emptySet()
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> =
                { mapOf(originalFile(1L) to first, originalFile(2L) to second) }
        }
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {},
            downloadHistory = history, historyDispatcher = dispatcher, historyTimeoutDispatcher = dispatcher)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        changes.emit(10L)
        runCurrent()
        advanceTimeBy(2_300)
        runCurrent()
        assertTrue(entered.isCompleted)
        assertEquals(setOf(originalFile(2L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.downloadPhotos("camera", listOf(originalFile(1L)))
        runCurrent()
        assertTrue(base.downloadedHandles.isNotEmpty())
        base.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        changes.emit(20L)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertEquals(setOf(originalFile(1L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        release.complete(Unit)
        runCurrent()
        assertEquals(setOf(originalFile(1L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.closeAndJoin()
    }

    @Test
    fun duplicateBrowseCannotDiscardAcceptedCatalog() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val release = CompletableDeferred<Unit>()
        val connection = object : WifiRemoteConnection by base {
            override suspend fun openCatalog(): List<DateGroup> {
                release.await()
                return base.openCatalog()
            }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDates("camera")
        release.complete(Unit)
        runCurrent()
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(browser.open && !browser.loading && browser.dates.isNotEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun initialHistoryObserverThatNeverRegistersDoesNotBlockGallery() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges: Flow<Long?> = flow { awaitCancellation() }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>) = identities
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> base }, {}, {}, downloadHistory = history,
            historyDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            historyTimeoutDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        advanceTimeBy(2_100)
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.loading)
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.dates.isNotEmpty())
    }

    @Test
    fun timedOutHistoryCannotRestoreAfterItsUncancellableLookupReturns() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val release = CompletableDeferred<Unit>()
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> =
                withContext(NonCancellable) { release.await(); identities }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> =
                { mapOf(originalFile(1L) to identity) }
        }
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history,
            historyDispatcher = dispatcher, initialHistoryTimeoutMs = 100, historyTimeoutDispatcher = dispatcher)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        advanceTimeBy(101)
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.loading)
        release.complete(Unit)
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
        controller.leavePhotoBrowser("camera")
        runCurrent()
    }

    @Test
    fun observerFailureAbandonsPendingInitialLookupImmediately() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val failed = CompletableDeferred<Unit>()
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges: Flow<Long?> = flow { emit(null); failed.await(); error("observer failed") }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> { awaitCancellation() }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> base }, {}, {}, downloadHistory = history,
            historyDispatcher = dispatcher, historyTimeoutDispatcher = dispatcher)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        failed.complete(Unit)
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.loading)
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.dates.isNotEmpty())
    }

    @Test
    fun mediaChangesRevalidateOnlyRestoredMarkersAndStopAfterClosingBrowser() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val second = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first().copy(handle = 2L), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val changes = MutableSharedFlow<Long?>(extraBufferCapacity = 1)
        var present = setOf(identity, second)
        var queries = 0
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges: Flow<Long?> = changes.onStart { emit(null) }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value; revision.value++ }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> {
                queries++
                return identities intersect present
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> = { mapOf(originalFile(1L) to identity, originalFile(2L) to second) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history, historyDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        assertEquals(setOf(originalFile(1L), originalFile(2L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        controller.downloadPhoto("camera", 3L)
        runCurrent()
        controller.onAppVisibilityChanged(false)
        controller.onAppVisibilityChanged(true)
        advanceTimeBy(300)
        runCurrent()
        assertEquals(2, queries)
        assertEquals(setOf(originalFile(1L), originalFile(2L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        base.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        changes.emit(null)
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(setOf(originalFile(1L), originalFile(2L), originalFile(3L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        present = setOf(second)
        changes.emit(null)
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(setOf(originalFile(2L), originalFile(3L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.leavePhotoBrowser("camera")
        runCurrent()
        assertEquals(0, changes.subscriptionCount.value)
    }

    @Test
    fun knownMediaChangesOnlyRevalidateAffectedRestoredRecords() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val first = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val second = first.copy(handle = 2L)
        val changes = MutableSharedFlow<Long?>(extraBufferCapacity = 10)
        val requests = mutableListOf<Set<WifiDownloadHistoryIdentity>>()
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges: Flow<Long?> = changes.onStart { emit(null) }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>) = identities
            override suspend fun snapshot(identities: Set<WifiDownloadHistoryIdentity>) =
                mapOf(first to MediaFingerprint(10, "one"), second to MediaFingerprint(20, "two"))
            override suspend fun revalidate(records: Map<WifiDownloadHistoryIdentity, MediaFingerprint?>): Set<WifiDownloadHistoryIdentity> {
                requests += records.keys
                return records.keys - first
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> =
                { mapOf(originalFile(1L) to first, originalFile(2L) to second) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history, historyDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        val savedBefore = registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads
        changes.emit(20L)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertTrue(savedBefore === registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        requests.clear()
        changes.emit(99L)
        advanceTimeBy(300)
        runCurrent()
        assertTrue(requests.isEmpty())
        changes.emit(10L)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf(setOf(first)), requests)
        assertEquals(setOf(originalFile(2L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        changes.emit(null)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertEquals(setOf(second), requests.last())
    }

    @Test
    fun unrelatedNotificationDuringRevalidationDoesNotDiscardDeletionOrTriggerFullQuery() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val first = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val second = first.copy(handle = 2L)
        val changes = MutableSharedFlow<Long?>(extraBufferCapacity = 10)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val requests = mutableListOf<Set<WifiDownloadHistoryIdentity>>()
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges: Flow<Long?> = changes.onStart { emit(null) }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>) = identities
            override suspend fun snapshot(identities: Set<WifiDownloadHistoryIdentity>) =
                mapOf(first to MediaFingerprint(10, "one"), second to MediaFingerprint(20, "two"))
            override suspend fun revalidate(records: Map<WifiDownloadHistoryIdentity, MediaFingerprint?>): Set<WifiDownloadHistoryIdentity> {
                requests += records.keys
                entered.complete(Unit)
                release.await()
                return records.keys - first
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> =
                { mapOf(originalFile(1L) to first, originalFile(2L) to second) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history, historyDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        changes.emit(10L)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertTrue(entered.isCompleted)
        changes.emit(99L)
        runCurrent()
        release.complete(Unit)
        runCurrent()
        assertEquals(setOf(originalFile(2L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf(setOf(first)), requests)
    }

    @Test
    fun restoredMediaIndexHandlesLargeCatalogAndSharedMediaIds() = runTest {
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val index = RestoredHistoryIndex()
        repeat(10_000) { i -> index.add(originalFile(i.toLong()), identity.copy(handle = i.toLong()) to MediaFingerprint(i.toLong(), "digest")) }
        index.add(originalFile(10_000), identity.copy(handle = 10_000) to MediaFingerprint(123, "digest"))
        val affected = index.candidates(setOf(123))
        assertEquals(setOf(originalFile(123), originalFile(10_000)), affected.keys)
        assertEquals(10_001, index.candidates(null).size)
        index.remove(originalFile(123))
        assertEquals(setOf(originalFile(10_000)), index.candidates(setOf(123)).keys)
    }

    @Test
    fun manyDistinctNotificationsFallBackToFullRevalidation() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val changes = MutableSharedFlow<Long?>(extraBufferCapacity = 300)
        val requests = mutableListOf<Set<WifiDownloadHistoryIdentity>>()
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges: Flow<Long?> = changes.onStart { emit(null) }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>) = identities
            override suspend fun snapshot(identities: Set<WifiDownloadHistoryIdentity>) = mapOf(identity to MediaFingerprint(1, "one"))
            override suspend fun revalidate(records: Map<WifiDownloadHistoryIdentity, MediaFingerprint?>): Set<WifiDownloadHistoryIdentity> {
                requests += records.keys
                return records.keys
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> = { mapOf(originalFile(1L) to identity) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history, historyDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        repeat(257) { changes.emit(it.toLong() + 1000) }
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf(setOf(identity)), requests)
    }

    @Test
    fun continuousChangesDuringInitialLookupDoNotBlockOpeningCatalog() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val changes = MutableSharedFlow<Long?>(extraBufferCapacity = 1)
        var queries = 0
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges: Flow<Long?> = changes.onStart { emit(null) }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> {
                queries++
                if (queries <= 8) {
                    changes.emit(null)
                    kotlinx.coroutines.yield()
                }
                return identities
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> = { mapOf(originalFile(1L) to identity) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history, historyDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(browser.open && !browser.loading)
        assertTrue(browser.savedDownloads.isEmpty())
        assertTrue(queries in 2..3, "initial lookup must have bounded retries: $queries")
    }

    @Test
    fun mediaChangeDuringLookupCannotRestoreStaleMarkers() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val changes = MutableSharedFlow<Long?>(extraBufferCapacity = 1)
        val gate = CompletableDeferred<Unit>()
        var queries = 0
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges: Flow<Long?> = changes.onStart { emit(null) }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> {
                queries++
                if (queries == 1) { gate.await(); return identities }
                return emptySet()
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> = { mapOf(originalFile(1L) to identity) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history, historyDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        changes.emit(null)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
        assertEquals(2, queries)
    }
    @Test
    fun changesDuringRevalidationAreRetriedAndClearCannotRestoreResults() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val changes = MutableSharedFlow<Long?>(extraBufferCapacity = 100)
        val gate = CompletableDeferred<Unit>()
        var queries = 0
        var present = true
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges: Flow<Long?> = changes.onStart { emit(null) }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value; revision.value++ }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> {
                queries++
                if (queries == 2) { gate.await(); return identities }
                return if (present) identities else emptySet()
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> = { mapOf(originalFile(1L) to identity) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history, historyDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        repeat(50) { changes.emit(null) }
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertEquals(2, queries)
        present = false
        changes.emit(null)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertEquals(3, queries)
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
        history.clear()
        changes.emit(null)
        advanceTimeBy(300)
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
        assertEquals(3, queries)
    }

    @Test
    fun clearDuringRevalidationCannotRestoreOldResults() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val changes = MutableSharedFlow<Long?>(extraBufferCapacity = 1)
        val gate = CompletableDeferred<Unit>()
        var queries = 0
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges: Flow<Long?> = changes.onStart { emit(null) }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value; revision.value++ }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> {
                if (++queries > 1) gate.await()
                return identities
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> = { mapOf(originalFile(1L) to identity) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history, historyDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        changes.emit(null)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertEquals(2, queries)
        history.clear()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
    }

    @Test
    fun observerFailureCannotPublishAnInFlightRevalidation() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val changes = MutableSharedFlow<Int>(extraBufferCapacity = 2)
        val gate = CompletableDeferred<Unit>()
        var queries = 0
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override val mediaChanges: Flow<Long?> = kotlinx.coroutines.flow.flow {
                emit(null)
                changes.collect { if (it == 1) emit(null) else error("observer failed") }
            }
            override suspend fun setEnabled(value: Boolean) { enabled.value = value; revision.value++ }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> {
                if (++queries == 2) gate.await()
                return identities
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> = { mapOf(originalFile(1L) to identity) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history, historyDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        assertEquals(setOf(originalFile(1L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        changes.emit(1)
        runCurrent()
        advanceTimeBy(300)
        runCurrent()
        assertEquals(2, queries)
        changes.emit(2)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
    }

    @Test
    fun historyLookupRunsOnBackgroundDispatcher() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val dispatcher = CompletableDeferred<Any?>()
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> {
                dispatcher.complete(currentCoroutineContext()[ContinuationInterceptor])
                return emptySet()
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> base }, {}, {}, downloadHistory = history)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        assertEquals(Dispatchers.Default, dispatcher.await())
    }

    @Test
    fun largeHistoryRunsOffCallerAndCannotPublishAfterCancellation() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val lookupStarted = CompletableDeferred<Int>()
        val gate = CompletableDeferred<Unit>()
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> {
                lookupStarted.complete(identities.size)
                gate.await()
                return identities
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> = {
                assertEquals(Dispatchers.Default, currentCoroutineContext()[ContinuationInterceptor])
                (1L..100_000L).associate { originalFile(it) to identity }
            }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        assertEquals(1, lookupStarted.await())
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.loading)
        controller.cancelPhotoOperation("camera")
        gate.complete(Unit)
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
    }

    @Test
    fun clearingWhileHistoryLookupIsPendingCannotRestoreStaleMarkers() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val gate = CompletableDeferred<Unit>()
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override suspend fun setEnabled(value: Boolean) { enabled.value = value; revision.value++ }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> {
                gate.await()
                return identities
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> =
                { mapOf(originalFile(1L) to identity) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history, historyDispatcher = testScheduler.let { kotlinx.coroutines.test.StandardTestDispatcher(it) })
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        history.clear()
        gate.complete(Unit)
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
    }

    @Test
    fun oldCatalogHistoryCannotPublishAfterGenerationChanges() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val gate = CompletableDeferred<Unit>()
        val secondCatalog = CompletableDeferred<Unit>()
        var catalogCalls = 0
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override suspend fun setEnabled(value: Boolean) { enabled.value = value }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>): Set<WifiDownloadHistoryIdentity> {
                withContext(NonCancellable) { gate.await() }
                return identities
            }
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override suspend fun openCatalog(): List<DateGroup> {
                if (++catalogCalls == 2) secondCatalog.await()
                return base.openCatalog()
            }
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> =
                { mapOf(originalFile(1L) to identity) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {},
            downloadHistory = history, historyDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.cancelPhotoOperation("camera")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        assertEquals(2, catalogCalls)
        gate.complete(Unit)
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.dates.isEmpty())
        secondCatalog.complete(Unit)
    }

    @Test
    fun clearingHistoryRemovesRestoredMarkersButKeepsThisSessionDownloads() = runTest {
        val registry = CameraSessionRegistry()
        val base = datedConnection()
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, base.photos.first(), 10, 11, WifiPhotoDownloadFormat.Original)!!
        val history = object : DownloadHistory {
            override val enabled = MutableStateFlow(true)
            override val revision = MutableStateFlow(0L)
            override suspend fun setEnabled(value: Boolean) { enabled.value = value; revision.value++ }
            override suspend fun clear() { revision.value++ }
            override suspend fun existing(identities: Set<WifiDownloadHistoryIdentity>) = identities
            override suspend fun record(identity: WifiDownloadHistoryIdentity, mediaId: Long, expectedRevision: Long) {}
        }
        val connection = object : WifiRemoteConnection by base {
            override fun historyIdentitiesSnapshot(camera: String): suspend () -> Map<WifiPhotoDownload, WifiDownloadHistoryIdentity> =
                { mapOf(originalFile(1L) to identity) }
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {}, downloadHistory = history, historyDispatcher = testScheduler.let { kotlinx.coroutines.test.StandardTestDispatcher(it) })
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        assertEquals(setOf(originalFile(1L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        base.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        controller.downloadPhoto("camera", 2L)
        runCurrent()
        history.clear()
        runCurrent()
        assertEquals(setOf(originalFile(2L)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
    }
    @Test
    fun previewIndexTracksDayReloadAndCatalogRefreshWithReusedHandles() = runTest {
        fun photo(handle: Long, date: String, id: String, mime: String) =
            WifiCameraPhoto(handle, "$id.$mime", 100, mime, date, captureId = id)
        val connection = Connection().apply {
            photos = listOf(
                photo(42, "20240501T100000", "a", "image/jpeg"),
                photo(43, "20240501T100000", "a", "image/x-sony-arw"),
                photo(42, "20240502T100000", "b", "image/jpeg"),
                photo(44, "20240502T100000", "b", "image/x-sony-arw"),
            )
            unavailablePreviews += 42L
        }
        val controller = WifiRemoteController(backgroundScope, CameraSessionRegistry(), { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        controller.showPhotoPreview("camera", 42)
        runCurrent()
        assertEquals(listOf(42L, 43L), connection.screenPreviewRequests)
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        controller.showPhotoPreview("camera", 42)
        runCurrent()
        assertEquals(listOf(42L, 43L, 42L, 44L), connection.screenPreviewRequests)
        connection.photos = listOf(
            photo(42, "20240502T100000", "c", "image/jpeg"),
            photo(45, "20240502T100000", "c", "image/x-sony-arw"),
        )
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        controller.showPhotoPreview("camera", 42)
        runCurrent()
        assertEquals(listOf(42L, 43L, 42L, 44L, 42L, 45L), connection.screenPreviewRequests)
        connection.photos = listOf(
            photo(42, "20240502T100000", "d", "image/jpeg"),
            photo(46, "20240502T100000", "d", "image/x-sony-arw"),
        )
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        controller.showPhotoPreview("camera", 42)
        runCurrent()
        assertEquals(listOf(42L, 43L, 42L, 44L, 42L, 45L, 42L, 46L), connection.screenPreviewRequests)
        controller.closeAndJoin()
    }

    @Test
    fun dateBrowsingKeepsOneGenerationAndNeverReEnumeratesTheCard() = runTest {
        val registry = CameraSessionRegistry()
        val connection = datedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        var browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(browser.open)
        assertFalse(browser.loading)
        assertEquals(listOf(DateGroup("2024-05-02", 1, 3L), DateGroup("2024-05-01", 1, 2L)), browser.dates)
        assertEquals(2, browser.totalObjects)
        assertNull(browser.dateKey)
        assertTrue(browser.photos.isEmpty())
        assertTrue(connection.thumbnailRequests.isEmpty(), "The day list starts no thumbnails")
        val generation = browser.browserGeneration
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals("2024-05-01", browser.dateKey)
        assertEquals(listOf(1L, 2L), browser.photos.map { it.handle })
        assertEquals(1, browser.totalObjects)
        assertEquals(generation, browser.browserGeneration)
        assertTrue(connection.thumbnailRequests.isEmpty(), "A day page waits for the viewport")
        controller.requestThumbnails("camera", browser.pageRevision, listOf("a"), emptyList())
        runCurrent()
        assertEquals(listOf(2L), connection.thumbnailRequests, "The RAW file is the capture's thumbnail")
        // The saved marker and the handle index outlive switching days (cross-date selection/download).
        connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        controller.downloadPhoto("camera", 1L)
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        controller.showDates("camera")
        browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertNull(browser.dateKey)
        assertTrue(browser.photos.isEmpty())
        assertEquals(generation, browser.browserGeneration)
        assertEquals(setOf(originalFile(1L)), browser.savedDownloads)
        controller.downloadPhoto("camera", 3L)
        runCurrent()
        assertEquals(listOf(1L, 3L), connection.downloadedHandles)
        controller.browseDate("camera", "2023-01-01")
        runCurrent()
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey, "Unknown days are ignored")
        assertEquals(1, connection.catalogOpens)
        assertEquals(
            listOf("2024-05-01", "2024-05-02"), connection.dayRequests
        )
        // An explicit refresh is the only thing that opens a new generation and re-reads the card.
        controller.browseDates("camera")
        runCurrent()
        browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(browser.browserGeneration > generation)
        assertTrue(browser.savedDownloads.isEmpty())
        assertEquals(2, connection.catalogOpens)
        controller.closeAndJoin()
    }

    @Test
    fun failedDayListCanBeRetriedAndFlatBrowsingLeavesGroupedMode() = runTest {
        val registry = CameraSessionRegistry()
        val connection = datedConnection().apply { failCatalog = true }
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        var browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(browser.failed)
        assertFalse(browser.loading)
        assertTrue(browser.dates.isEmpty())
        connection.failCatalog = false
        controller.browseDates("camera")
        runCurrent()
        browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertFalse(browser.failed)
        assertEquals(2, browser.dates.size)
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals("2024-05-02", browser.dateKey)
        assertEquals(1, browser.photos.size)
        controller.closeAndJoin()
    }

    @Test
    fun viewerLoadsPairedJpegScreenPreviewOnDemandWithoutReplacingGridThumbnails() = runTest {
        val connection = pagedConnection()
        connection.thumbnailImage = PreviewBitmap(160, 80)
        val controller = WifiRemoteController(
            backgroundScope,
            CameraSessionRegistry(),
            { _, _ -> connection },
            {},
            {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val rev = controller.sessions.value["CAMERA"]!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev, listOf("photo:${pageSize - 2}"), emptyList())
        runCurrent()
        assertTrue(connection.screenPreviewRequests.isEmpty())
        val thumbnails = controller.thumbnails.value
        assertEquals(160, thumbnails.getValue((pageSize - 2) * 2L + 1).width)
        connection.screenPreviewGate = CompletableDeferred()
        model.openPhoto("photo:${pageSize - 2}")
        runCurrent()
        assertEquals(listOf((pageSize - 2) * 2L), connection.screenPreviewRequests)
        assertTrue(controller.photoPreview.value!!.loading)
        assertNull(controller.photoPreview.value!!.image)
        connection.screenPreviewGate!!.complete(Unit)
        runCurrent()
        assertEquals(1600, controller.photoPreview.value!!.image!!.width)
        assertFalse(controller.photoPreview.value!!.loading)
        assertEquals(thumbnails, controller.thumbnails.value)
        model.viewPhotoAt(pageSize - 2)
        runCurrent()
        assertEquals(listOf((pageSize - 2) * 2L), connection.screenPreviewRequests)
        model.closePhoto()
        assertNull(controller.photoPreview.value)
        controller.closeAndJoin()
    }

    @Test
    fun swipingDiscardsLatePreviewAndFailureKeepsBrowserUsable() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        connection.unavailablePreviews += 0L
        val delayed = CompletableDeferred<Unit>()
        connection.screenPreviewGate = delayed
        connection.ignorePreviewCancellation = true
        model.openPhoto("photo:0")
        runCurrent()
        connection.screenPreviewGate = null
        model.viewPhotoAt(1)
        runCurrent()
        assertEquals(2L, controller.photoPreview.value!!.handle)
        delayed.complete(Unit)
        runCurrent()
        assertEquals(2L, controller.photoPreview.value!!.handle)
        connection.failScreenPreview = true
        model.viewPhotoAt(2)
        runCurrent()
        assertNull(controller.photoPreview.value!!.image)
        assertFalse(controller.photoPreview.value!!.loading)
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.failed)
        model.viewPhotoAt(2)
        runCurrent()
        assertEquals(listOf(0L, 2L, 4L, 5L), connection.screenPreviewRequests)
        controller.closeAndJoin()
        assertNull(controller.photoPreview.value)
    }

    @Test
    fun closingBlockedPreviewImmediatelyResumesThumbnails() = runTest {
        val connection = pagedConnection()
        val controller = WifiRemoteController(backgroundScope, CameraSessionRegistry(), { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val revision = controller.sessions.value["CAMERA"]!!.wifiRemote.photoBrowser.pageRevision
        val delayed = CompletableDeferred<Unit>()
        connection.screenPreviewGate = delayed
        connection.ignorePreviewCancellation = true
        model.openPhoto("photo:0")
        runCurrent()
        model.closePhoto()
        controller.requestThumbnails("camera", revision, listOf("photo:1"), emptyList())
        runCurrent()
        assertEquals(listOf(3L), connection.thumbnailRequests)
        delayed.complete(Unit)
        runCurrent()
        assertNull(controller.photoPreview.value)
        controller.closeAndJoin()
    }

    @Test
    fun stalePreviewCompletionDoesNotReleaseNewPreviewHold() = runTest {
        val connection = pagedConnection()
        val controller = WifiRemoteController(backgroundScope, CameraSessionRegistry(), { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val revision = controller.sessions.value["CAMERA"]!!.wifiRemote.photoBrowser.pageRevision
        val old = CompletableDeferred<Unit>()
        val latest = CompletableDeferred<Unit>()
        connection.ignorePreviewCancellation = true
        connection.screenPreviewGate = old
        model.openPhoto("photo:0")
        runCurrent()
        connection.screenPreviewGate = latest
        model.viewPhotoAt(1)
        runCurrent()
        controller.requestThumbnails("camera", revision, listOf("photo:2"), emptyList())
        old.complete(Unit)
        runCurrent()
        assertTrue(connection.thumbnailRequests.isEmpty())
        assertEquals(2L, controller.photoPreview.value!!.handle)
        latest.complete(Unit)
        runCurrent()
        assertEquals(listOf(5L), connection.thumbnailRequests)
        controller.closeAndJoin()
    }

    @Test
    fun downloadCancelsPendingPreviewAndDayChangeClearsIt() = runTest {
        val connection = twoDayConnection()
        val controller = WifiRemoteController(
            backgroundScope,
            CameraSessionRegistry(),
            { _, _ -> connection },
            {},
            {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        connection.screenPreviewGate = CompletableDeferred()
        model.openPhoto("photo:0")
        runCurrent()
        controller.downloadPhoto("camera", 1L)
        runCurrent()
        assertNull(controller.photoPreview.value)
        model.viewPhotoAt(1)
        runCurrent()
        assertEquals(listOf(0L), connection.screenPreviewRequests)
        connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        connection.screenPreviewGate = null
        runCurrent()
        model.viewPhotoAt(1)
        runCurrent()
        assertEquals(2L, controller.photoPreview.value!!.handle)
        model.closePhoto()
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        assertNull(controller.photoPreview.value)
        model.openPhoto("photo:2")
        runCurrent()
        assertEquals(4L, controller.photoPreview.value!!.handle)
        controller.closeAndJoin()
    }

    @Test
    fun photoViewerCrossesPageBoundariesInBothDirectionsAndBackReturnsToGrid() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.openPhoto("photo:${pageSize - 2}")
        assertEquals(pageSize - 2, model.viewedPhotoIndex)
        model.viewPhotoAt(pageSize - 1)
        assertEquals(pageSize - 1, model.viewedPhotoIndex)
        model.viewPhotoAt(pageSize)
        runCurrent()
        assertEquals(pageSize, model.viewedPhotoIndex)
        assertEquals(listOf(UNKNOWN_DATE_KEY), connection.dayRequests, "Viewing within a day makes no extra catalog request")
        val lastIndex = groupCameraPhotos(registry.get("camera")!!.wifiRemote.photoBrowser.photos).lastIndex
        model.viewPhotoAt(lastIndex)
        model.viewPhotoAt(lastIndex + 1)
        assertEquals(lastIndex, model.viewedPhotoIndex, "Stop at the end of the day")
        model.viewPhotoAt(0)
        model.viewPhotoAt(-1)
        assertEquals(0, model.viewedPhotoIndex, "Stop at the start of the day")
        model.navigateBack { error("Viewer must return to grid") }
        assertNull(model.viewedPhotoIndex)
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(UNKNOWN_DATE_KEY, registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        assertEquals(1, connection.previewStarts)
        model.navigateBack { error("Grid must return to day list") }
        runCurrent()
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        model.navigateBack { error("Day list must return to live view") }
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(2, connection.previewStarts)
        controller.closeAndJoin()
    }

    @Test
    fun failedDayLoadCanBeRetriedAndKeepsDayList() = runTest {
        val registry = CameraSessionRegistry()
        val connection = datedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        connection.failDay = true
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        val failed = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(failed.failed)
        assertFalse(failed.loading)
        assertNull(failed.dateKey)
        connection.failDay = false
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        val recovered = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals("2024-05-02", recovered.dateKey)
        assertFalse(recovered.failed)
        assertEquals(listOf("2024-05-02", "2024-05-02"), connection.dayRequests)
        controller.closeAndJoin()
    }

    @Test
    fun viewerNavigatesDuringDownloadAndSelectionTapsDoNotOpenIt() = runTest {
        val registry = CameraSessionRegistry()
        val connection = datedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        model.togglePhotoSelection("b")
        model.openPhoto("b")
        assertNull(model.viewedPhotoIndex)
        model.clearPhotoSelection()
        model.openPhoto("b")
        model.viewPhotoAt(-1)
        assertEquals(0, model.viewedPhotoIndex)
        controller.downloadPhoto("camera", 3)
        runCurrent()
        model.viewPhotoAt(0)
        assertEquals(0, model.viewedPhotoIndex, "Viewing loaded photos remains available during download")
        model.viewPhotoAt(1)
        assertEquals(0, model.viewedPhotoIndex, "Stops at the end of the day")
        controller.cancelPhotoOperation("camera")
        runCurrent()
        model.closePhoto()
        controller.showDates("camera")
        runCurrent()
        connection.dayGate = CompletableDeferred()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.loading)
        model.previewPhoto("a")
        assertNull(model.viewedPhotoIndex, "previewPhoto must be refused while a day loads")
        connection.dayGate!!.complete(Unit)
        runCurrent()
        assertNull(model.viewedPhotoIndex, "Completing a day load must not reopen the viewer")
        assertEquals("2024-05-01", registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        controller.closeAndJoin()
    }

    @Test
    fun previewKeepsSelectionAndModeAcrossDaysAndViewerCanToggleThePhoto() = runTest {
        val registry = CameraSessionRegistry()
        val connection = twoDayConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        // Cross-day selection: one capture on 2024-05-02, one on 2024-05-01.
        model.togglePhotoSelection("photo:0")
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        model.reconcilePhotoSelection()
        model.togglePhotoSelection("photo:2")
        val selection = model.selectedPhotoIds.toList()
        assertEquals(listOf("photo:0", "photo:2"), selection)

        // Tap-to-open stays guarded by selection mode; the magnifier entry is not.
        model.openPhoto("photo:3")
        assertNull(model.viewedPhotoIndex)
        model.previewPhoto("photo:3")
        assertEquals(1, model.viewedPhotoIndex)
        assertEquals(selection, model.selectedPhotoIds.toList(), "Opening a preview must not touch the selection")

        // The viewer toggles the photo it shows; the selection mode survives either way.
        model.togglePhotoSelection("photo:3")
        assertEquals(selection + "photo:3", model.selectedPhotoIds.toList())
        model.togglePhotoSelection("photo:3")
        assertEquals(selection, model.selectedPhotoIds.toList())
        model.togglePhotoSelection("photo:2") // deselect the first 2024-05-01 capture
        assertEquals(listOf("photo:0"), model.selectedPhotoIds.toList())
        // Swiping to a neighbour on the same day is unchanged and keeps the selection.
        model.viewPhotoAt(0)
        assertEquals(0, model.viewedPhotoIndex)
        assertEquals(listOf("photo:0"), model.selectedPhotoIds.toList())

        // Closing returns to the grid with selection (and thereby selection mode) intact.
        model.closePhoto()
        assertNull(model.viewedPhotoIndex)
        model.reconcilePhotoSelection()
        assertEquals(listOf("photo:0"), model.selectedPhotoIds.toList())
        assertTrue(model.selectedPhotoIds.isNotEmpty())

        // Unknown captures (not on this page) cannot be previewed.
        model.previewPhoto("photo:0")
        assertNull(model.viewedPhotoIndex, "photo:0 is on page 1, not the current page")
        model.previewPhoto("missing")
        assertNull(model.viewedPhotoIndex)

        // A refresh still invalidates the selection even if a preview happened in between.
        model.previewPhoto("photo:$pageSize")
        model.closePhoto()
        openFirstDay(controller)
        model.reconcilePhotoSelection()
        assertTrue(model.selectedPhotoIds.isEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun batchSummaryIsClearedWhenTheSelectionChanges() = runTest {
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> pagedConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val summary = WifiBatchSummary(3, mapOf(WifiSkipReason.NoJpeg to 1))
        model.togglePhotoSelection("photo:0")
        model.recordBatchSummary(summary)
        assertEquals(summary, model.batchSummary)
        model.togglePhotoSelection("photo:1")
        assertNull(model.batchSummary)
        model.recordBatchSummary(summary)
        model.clearPhotoSelection()
        assertNull(model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun successfulBatchSettlesOffscreenAndKeepsItsFirstDisplayDeadlineAcrossPreview() = runTest {
        val registry = CameraSessionRegistry()
        val connection = plannerConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        listOf("jr", "h", "big").forEach(model::togglePhotoSelection)
        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, registry.get("camera")!!.wifiRemote) {
            controller.downloadPhotos("camera", it)
        }
        runCurrent()
        assertFalse(model.batchSummarySettled())
        assertEquals(setOf("jr", "h", "big"), model.selectedPhotoIds)

        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        val state = registry.get("camera")!!.wifiRemote
        assertEquals(WifiImageTransferStatus.Saved, state.imageTransfer.status)
        assertTrue(model.selectedPhotoIds.isEmpty(), "downloaded and skipped captures leave the selection")
        val result = checkNotNull(model.batchResult)
        assertEquals(WifiBatchSummary(1, mapOf(WifiSkipReason.NoJpeg to 1, WifiSkipReason.TooLarge to 1)), result.summary)

        advanceTimeBy(9_000)
        assertEquals(5.seconds, model.batchResultRemaining(result), "the clock starts on first display")
        model.noteBatchResultShown(result)
        advanceTimeBy(2_000)
        model.previewPhoto("jr")
        assertNotNull(model.viewedPhotoIndex)
        model.closePhoto()
        assertNull(model.viewedPhotoIndex)
        assertTrue(model.batchResult === result)
        model.noteBatchResultShown(result)
        assertEquals(3.seconds, model.batchResultRemaining(result))

        model.previewPhoto("jr")
        advanceTimeBy(3_001)
        model.closePhoto()
        assertTrue(model.batchResultRemaining(result) < 0.seconds)
        model.expireBatchResult(result)
        assertNull(model.batchResult)
        assertFalse(model.showsTransfer(state.imageTransfer), "the generic Saved line cannot replace an expired summary")
        controller.closeAndJoin()
    }

    @Test
    fun explicitSkipContinuesOnlyRemainingFilesAndKeepsOriginalTotals() = runTest {
        val registry = CameraSessionRegistry()
        val connection = plannerConnection().apply { downloadResults = Channel(Channel.UNLIMITED) }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        fun state() = registry.get("camera")!!.wifiRemote
        val download: (List<WifiPhotoDownload>) -> Unit = { controller.downloadPhotos("camera", it) }
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        model.togglePhotoSelection("jr")
        model.requestBatchDownload(WifiFormatPolicy.Original, state(), download)
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed, skippableFileFailure = true))
        runCurrent()
        assertTrue(model.canSkipFailedBatchFile(state()))
        val stale = state().copy(photoBrowser = state().photoBrowser.copy(
            browserGeneration = state().photoBrowser.browserGeneration + 1))
        assertFalse(model.canSkipFailedBatchFile(stale))
        val remaining = model.retryableBatchDownloads(state())
        assertFalse(model.canSkipFailedBatchFile(state().copy(photoBrowser = state().photoBrowser.copy(
            savedDownloads = state().photoBrowser.savedDownloads + remaining.last()))))
        assertFalse(model.canSkipFailedBatchFile(state().copy(imageTransfer =
            state().imageTransfer.copy(skippableFileFailure = false))))
        val before = connection.downloadedHandles.toList()
        val confirmedFailure = checkNotNull(model.skippableBatchFailure(state()))
        model.skipFailedBatchFile(confirmedFailure, download)
        model.skipFailedBatchFile(confirmedFailure, download)
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertEquals(before.size + 1, connection.downloadedHandles.size)
        assertFalse(connection.downloadedHandles.last() in before)
        assertEquals(2, model.batchResult?.total?.downloaded)
        assertEquals(1, model.batchResult?.total?.skippedCount)
        controller.closeAndJoin()
    }

    @Test
    fun staleSkipCallbackCannotSkipAnotherFailureOrRetriedSameFile() = runTest {
        val registry = CameraSessionRegistry()
        val connection = plannerConnection().apply { downloadResults = Channel(Channel.UNLIMITED) }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        fun state() = registry.get("camera")!!.wifiRemote
        val download: (List<WifiPhotoDownload>) -> Unit = { controller.downloadPhotos("camera", it) }
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        listOf("h", "jr", "big").forEach { model.togglePhotoSelection(it) }
        model.requestBatchDownload(WifiFormatPolicy.Original, state(), download)
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed, skippableFileFailure = true))
        runCurrent()
        assertTrue(model.canSkipFailedBatchFile(state()))
        val originalFailure = checkNotNull(model.skippableBatchFailure(state()))
        val oldCallback = { model.skipFailedBatchFile(originalFailure, download) }
        model.retryFailedBatchDownloads(state(), download)
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed, skippableFileFailure = true))
        runCurrent()
        val count = connection.downloadedHandles.size
        oldCallback()
        runCurrent()
        assertEquals(count, connection.downloadedHandles.size, "a previous failure of the same file needs fresh confirmation")
        assertTrue(model.canSkipFailedBatchFile(state()))
        model.skipFailedBatchFile(checkNotNull(model.skippableBatchFailure(state())), download)
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed, skippableFileFailure = true))
        runCurrent()
        val afterNextFailure = connection.downloadedHandles.size
        oldCallback()
        runCurrent()
        assertEquals(afterNextFailure, connection.downloadedHandles.size, "a previous file's callback must not skip this file")
        assertTrue(model.canSkipFailedBatchFile(state()))
        model.skipFailedBatchFile(checkNotNull(model.skippableBatchFailure(state())), download)
        runCurrent()
        assertEquals(afterNextFailure + 1, connection.downloadedHandles.size)
        controller.closeAndJoin()
    }

    @Test
    fun failedAndCancelledBatchesKeepTheirSelectionUntilRetrySucceeds() = runTest {
        val registry = CameraSessionRegistry()
        val connection = plannerConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        fun state() = registry.get("camera")!!.wifiRemote
        val download: (List<WifiPhotoDownload>) -> Unit = { controller.downloadPhotos("camera", it) }
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        model.togglePhotoSelection("jr")
        model.requestBatchDownload(WifiFormatPolicy.Original, state(), download)
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed))
        runCurrent()
        assertEquals(WifiImageTransferStatus.Failed, state().imageTransfer.status)
        assertNull(model.batchResult)
        model.pruneHiddenSelection(onlyUnsaved = true, saved = state().photoBrowser.savedDownloads)
        assertEquals(setOf("h", "jr"), model.selectedPhotoIds, "a partial save must preserve the batch selection")

        model.togglePhotoSelection("big")
        model.retryFailedBatchDownloads(state(), download)
        runCurrent()
        controller.cancelPhotoOperation("camera")
        runCurrent()
        assertEquals(WifiImageTransferStatus.Cancelled, state().imageTransfer.status)
        assertNull(model.batchResult)
        assertEquals(setOf("h", "jr", "big"), model.selectedPhotoIds)

        model.retryFailedBatchDownloads(state(), download)
        runCurrent()
        repeat(2) { connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved)) }
        runCurrent()
        assertEquals(WifiImageTransferStatus.Saved, state().imageTransfer.status)
        assertEquals(setOf("big"), model.selectedPhotoIds, "a selection made after submission survives the retry")
        assertEquals(WifiBatchSummary(2, emptyMap()), model.batchResult?.summary)
        assertEquals(WifiBatchSummary(3, emptyMap()), model.batchResult?.total, "the original batch total includes the first partial save")
        controller.closeAndJoin()
    }

    @Test
    fun retryTotalRetainsCrossDaySavesAndOriginalSkipsAcrossCancellation() = runTest {
        val registry = CameraSessionRegistry()
        val connection = twoDayConnection().apply {
            photos = photos.filterNot { it.handle == 7L }
            downloadResults = Channel(Channel.UNLIMITED)
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        fun state() = registry.get("camera")!!.wifiRemote
        val download: (List<WifiPhotoDownload>) -> Unit = { controller.downloadPhotos("camera", it) }
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        model.togglePhotoSelection("photo:0")
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        model.togglePhotoSelection("photo:2")
        model.togglePhotoSelection("photo:3")
        model.requestBatchDownload(WifiFormatPolicy.RawOnly, state(), download)
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed))
        runCurrent()
        model.retryFailedBatchDownloads(state(), download)
        runCurrent()
        controller.cancelPhotoOperation("camera")
        runCurrent()
        model.retryFailedBatchDownloads(state(), download)
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        val skips = mapOf(WifiSkipReason.NoRaw to 1)
        assertEquals(WifiBatchSummary(1, skips), model.batchResult?.summary)
        assertEquals(WifiBatchSummary(2, skips), model.batchResult?.total)
        controller.closeAndJoin()
    }

    @Test
    fun singlePhotoDownloadDropsAFailedOneFileBatchSummary() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        // A one-file batch for photo:0 fails.
        model.togglePhotoSelection("photo:0")
        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, registry.get("camera")!!.wifiRemote) {
            controller.downloadPhotos("camera", it)
        }
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed))
        runCurrent()
        assertFalse(model.batchSummarySettled())
        // Magnifier preview of another capture, then a single download from the viewer.
        model.previewPhoto("photo:1")
        assertEquals(1, model.viewedPhotoIndex)
        model.downloadSingleCapture(listOf(originalFile(2))) { controller.downloadPhotos("camera", it) }
        assertNull(model.batchSummary, "a single download must drop the batch summary")
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        model.closePhoto()
        assertNull(model.batchSummary, "closing the viewer must not resurrect the batch summary")
        assertFalse(
            model.batchSummarySettled(),
            "the failed one-file batch must not settle off a single save elsewhere",
        )
        val saved = registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads
        assertTrue(originalFile(0) !in saved, "photo:0 must remain unsaved")
        assertTrue("photo:0" in model.selectedPhotoIds, "photo:0 must stay selected")
        controller.closeAndJoin()
    }

    @Test
    fun singlePhotoDownloadClearsASettledBatchSummaryWhileBusy() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        // Batch A completes and latches.
        model.togglePhotoSelection("photo:0")
        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, registry.get("camera")!!.wifiRemote) {
            controller.downloadPhotos("camera", it)
        }
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertTrue(model.batchSummarySettled())
        model.previewPhoto("photo:0")
        assertTrue(model.batchSummarySettled(), "opening the viewer must keep the settled summary")
        // From the viewer: a single download that blocks busy.
        model.downloadSingleCapture(listOf(originalFile(2))) { controller.downloadPhotos("camera", it) }
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.imageTransfer.busy)
        assertFalse(model.batchSummarySettled(), "a busy single download must hide the settled summary")
        model.closePhoto()
        assertNull(model.batchSummary, "returning to the grid must not resurrect the batch summary")
        assertFalse(model.batchSummarySettled())
        controller.closeAndJoin()
    }

    @Test
    fun originalBatchReplacesASettledJpegOnlyBatchSummaryLatchedAcrossAPreview() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        fun state() = registry.get("camera")!!.wifiRemote
        val download: (List<WifiPhotoDownload>) -> Unit = { controller.downloadPhotos("camera", it) }
        // JpegOnly batch A (two JPGs) runs to completion and latches.
        model.togglePhotoSelection("photo:0")
        model.togglePhotoSelection("photo:1")
        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, state(), download)
        runCurrent()
        repeat(2) {
            connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
        }
        val summaryA = model.batchSummary
        assertEquals(WifiBatchSummary(2, emptyMap()), summaryA)
        // A preview round-trip clears the transfer result; the summary stays latched.
        model.previewPhoto("photo:0")
        runCurrent()
        model.closePhoto()
        runCurrent()
        assertEquals(WifiImageTransferStatus.Idle, state().imageTransfer.status)
        assertTrue(model.batchSummarySettled(), "batch A is latched across the preview")
        // Reselect the same captures for Original batch B: only the RAW files are still missing.
        model.togglePhotoSelection("photo:0")
        model.togglePhotoSelection("photo:1")
        val summaryB = model.batchPlan(WifiFormatPolicy.Original, state()).toSummary()
        var submitted: List<WifiPhotoDownload>? = null
        model.requestBatchDownload(WifiFormatPolicy.Original, state()) { downloads ->
            // The new batch's own summary is recorded before it is submitted, so the latched
            // summary of A can neither show nor settle off B's result.
            assertEquals(summaryB, model.batchSummary)
            assertFalse(model.batchSummarySettled(), "the latched summary of A must be dropped")
            submitted = downloads
            download(downloads)
        }
        assertEquals(listOf(originalFile(1), originalFile(3)), submitted)
        runCurrent()
        assertFalse(shouldShowBatchSummary(model.batchSummarySettled(), state().imageTransfer))
        repeat(2) {
            connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
        }
        assertEquals(summaryB, model.batchSummary)
        assertTrue(shouldShowBatchSummary(model.batchSummarySettled(), state().imageTransfer))
        controller.closeAndJoin()
    }

    @Test
    fun originalBatchMustNotSettleAFailedJpegOnlySummary() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        fun state() = registry.get("camera")!!.wifiRemote
        val download: (List<WifiPhotoDownload>) -> Unit = { controller.downloadPhotos("camera", it) }
        // A one-file JpegOnly batch A fails.
        model.togglePhotoSelection("photo:0")
        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, state(), download)
        runCurrent()
        val summaryA = model.batchSummary
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed))
        runCurrent()
        assertFalse(model.batchSummarySettled(), "the failed batch A must not settle")
        // Original batch B of the same selection (JPG + RAW) succeeds: only B's own summary settles.
        model.requestBatchDownload(WifiFormatPolicy.Original, state(), download)
        runCurrent()
        repeat(2) {
            connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
        }
        val transfer = state().imageTransfer
        assertEquals(WifiImageTransferStatus.Saved, transfer.status)
        assertTrue(model.batchSummary != summaryA, "batch A's summary was replaced by B's")
        assertEquals(WifiBatchSummary(2, emptyMap()), model.batchSummary)
        assertTrue(shouldShowBatchSummary(model.batchSummarySettled(), transfer))
        controller.closeAndJoin()
    }

    @Test
    fun previewIsRefusedWhileATransferIsBusyAndKeepsBatchSummaryAndSelection() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        // Park the download so the transfer stays busy (Downloading) until the gate opens.
        connection.downloadResults = Channel()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("photo:0")
        val summary = WifiBatchSummary(3, mapOf(WifiSkipReason.NoJpeg to 1))
        model.recordBatchSummary(summary)
        controller.downloadPhoto("camera", connection.photos.first().handle)
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.imageTransfer.busy)
        // The magnifier entry must not open the viewer mid-transfer, must not clear the
        // pending batch summary, and must not touch the selection.
        model.previewPhoto("photo:0")
        assertNull(model.viewedPhotoIndex, "previewPhoto must be refused while the transfer is busy")
        assertEquals(summary, model.batchSummary)
        assertEquals(listOf("photo:0"), model.selectedPhotoIds.toList())
        controller.cancelPhotoOperation("camera")
        runCurrent()
        // Once idle again, preview works and still keeps summary and selection.
        model.previewPhoto("photo:0")
        assertEquals(0, model.viewedPhotoIndex)
        assertEquals(summary, model.batchSummary)
        assertEquals(listOf("photo:0"), model.selectedPhotoIds.toList())
        model.closePhoto()
        assertNull(model.viewedPhotoIndex)
        assertEquals(summary, model.batchSummary, "closing the preview must keep the batch summary")
        controller.closeAndJoin()
    }

    @Test
    fun previewIsRefusedWhileADayLoadIsInFlight() = runTest {
        val registry = CameraSessionRegistry()
        val connection = twoDayConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        connection.dayGate = CompletableDeferred()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.loading)
        model.previewPhoto("photo:2")
        assertNull(model.viewedPhotoIndex, "previewPhoto must be refused while the day loads")
        connection.dayGate!!.complete(Unit)
        runCurrent()
        model.previewPhoto("photo:2")
        assertEquals(0, model.viewedPhotoIndex)
        controller.closeAndJoin()
    }

    @Test
    fun backDuringDownloadDoesNotDisconnectOrLeaveTheGallery() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 42L)
        runCurrent()

        model.navigateBack { error("Busy gallery must not exit remote shooting") }
        runCurrent()

        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(UNKNOWN_DATE_KEY, registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        assertTrue(registry.get("camera")!!.wifiRemote.imageTransfer.busy)
        assertFalse("connection" in connection.cleanup)
        controller.cancelPhotoOperation("camera")
        runCurrent()
        model.navigateBack { error("Grid must return to day list") }
        runCurrent()
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        model.navigateBack { error("Day list must return to live view") }
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(2, connection.previewStarts)
        controller.closeAndJoin()
    }

    @Test
    fun navigatingPhotosClearsSavedMessagesButRetainsDownloadedFiles() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection().apply {
            downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        }
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.openPhoto("photo:0")
        controller.downloadPhoto("camera", 0L)
        runCurrent()
        assertEquals("0.JPG", registry.get("camera")!!.wifiRemote.imageTransfer.filename)
        model.viewPhotoAt(0)
        controller.clearPhotoTransferResult("other-camera")
        assertEquals(
            WifiImageTransferStatus.Saved,
            registry.get("camera")!!.wifiRemote.imageTransfer.status
        )
        model.viewPhotoAt(1)
        assertEquals(WifiImageTransferState(), registry.get("camera")!!.wifiRemote.imageTransfer)
        controller.downloadPhoto("camera", 2L)
        runCurrent()
        assertEquals(
            WifiImageTransferStatus.Saved,
            registry.get("camera")!!.wifiRemote.imageTransfer.status
        )
        model.closePhoto()
        assertEquals(WifiImageTransferState(), registry.get("camera")!!.wifiRemote.imageTransfer)
        controller.downloadPhoto("camera", 4L)
        runCurrent()
        model.openPhoto("photo:3")
        assertEquals(WifiImageTransferState(), registry.get("camera")!!.wifiRemote.imageTransfer)
        assertEquals(
            setOf(originalFile(0L), originalFile(2L), originalFile(4L)),
            registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads,
        )
        controller.downloadPhoto("camera", 0L)
        runCurrent()
        assertEquals(3, connection.downloads)
        controller.closeAndJoin()
    }

    @Test
    fun clearingResultsPreservesDownloadsAndConversionsInProgress() = runTest {
        for (format in WifiPhotoDownloadFormat.entries) {
            val registry = CameraSessionRegistry()
            val connection = Connection().apply {
                photos = listOf(
                    WifiCameraPhoto(
                        42L,
                        "PHOTO.HIF",
                        100L,
                        "image/heif",
                        "",
                        captureId = "photo"
                    )
                )
            }
            val controller =
                WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
            val model = WifiRemoteViewModel("camera", controller)
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            openFirstDay(controller)
            controller.downloadPhoto("camera", 42L, format)
            runCurrent()
            val progress = registry.get("camera")!!.wifiRemote.imageTransfer
            assertTrue(progress.busy)
            controller.clearPhotoTransferResult("camera")
            model.openPhoto("photo")
            model.closePhoto()
            assertEquals(progress, registry.get("camera")!!.wifiRemote.imageTransfer)
            connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
            controller.clearPhotoTransferResult("camera")
            assertEquals(
                WifiImageTransferState(),
                registry.get("camera")!!.wifiRemote.imageTransfer
            )
            assertEquals(
                setOf(WifiPhotoDownload(42L, format)),
                registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads
            )
            controller.closeAndJoin()
        }
    }

    @Test
    fun pairedCapturesPreferCompanionPreviewsAndDownloadEachSelectedFormatIndependently() =
        runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection().apply {
            photos = listOf(
                WifiCameraPhoto(42, "ONE.HIF", 100, "image/heif", "", captureId = "one"),
                WifiCameraPhoto(43, "ONE.ARW", 100, "image/x-sony-arw", "", captureId = "one"),
                WifiCameraPhoto(44, "TWO.JPG", 100, "image/jpeg", "", captureId = "two"),
                WifiCameraPhoto(45, "TWO.ARW", 100, "image/x-sony-arw", "", captureId = "two"),
                WifiCameraPhoto(46, "THREE.HIF", 100, "image/heif", "", captureId = "three"),
            )
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val rev = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev, listOf("one", "two", "three"), emptyList())
        runCurrent()
        assertEquals(listOf(43L, 45L, 46L), connection.thumbnailRequests)
            controller.showPhotoPreview("camera", 42L)
            runCurrent()
            controller.showPhotoPreview("camera", 44L)
            runCurrent()
            assertEquals(listOf(42L, 44L), connection.screenPreviewRequests)
        connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        controller.downloadPhoto("camera", 42)
        runCurrent()
        assertEquals(setOf(originalFile(42)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.downloadPhoto("camera", 43)
        runCurrent()
        assertEquals(listOf(42L, 43L), connection.downloadedHandles)
        assertEquals(setOf(originalFile(42), originalFile(43)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.closeAndJoin()
    }

    @Test
    fun heifPairsFallBackToRawWhenCompanionPreviewIsMissingOrThrows() = runTest {
        for (throws in listOf(false, true)) {
            val connection = Connection().apply {
                photos = listOf(
                    WifiCameraPhoto(42, "ONE.HIF", 100, "image/heif", "", captureId = "one"),
                    WifiCameraPhoto(43, "ONE.ARW", 100, "image/x-sony-arw", "", captureId = "one"),
                )
                thumbnailImage = PreviewBitmap(160, 80)
                if (throws) failingPreviews += 42L else unavailablePreviews += 42L
            }
            val controller = WifiRemoteController(
                backgroundScope,
                CameraSessionRegistry(),
                { _, _ -> connection },
                {},
                {})
            val model = WifiRemoteViewModel("camera", controller)
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            openFirstDay(controller)
            val rev = controller.sessions.value["CAMERA"]!!.wifiRemote.photoBrowser.pageRevision
            controller.requestThumbnails("camera", rev, listOf("one"), emptyList())
            runCurrent()
            assertEquals(listOf(43L), connection.thumbnailRequests)
            val thumbnails = controller.thumbnails.value
            assertEquals(160, thumbnails.getValue(43L).width)
            model.openPhoto("one")
            runCurrent()
            assertEquals(listOf(42L, 43L), connection.screenPreviewRequests)
            assertEquals(42L, controller.photoPreview.value!!.handle)
            assertEquals(connection.screenPreviewImage, controller.photoPreview.value!!.image)
            assertFalse(controller.photoPreview.value!!.loading)
            assertEquals(thumbnails, controller.thumbnails.value)
            controller.closeAndJoin()
        }
    }

    @Test
    fun unavailableHeifAndRawPreviewsKeepTheRawGalleryThumbnail() = runTest {
        val connection = Connection().apply {
            photos = listOf(
                WifiCameraPhoto(42, "ONE.HIF", 100, "image/heif", "", captureId = "one"),
                WifiCameraPhoto(43, "ONE.ARW", 100, "image/x-sony-arw", "", captureId = "one"),
            )
            thumbnailImage = PreviewBitmap(160, 80)
            unavailablePreviews += listOf(42L, 43L)
        }
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val rev = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev, listOf("one"), emptyList())
        runCurrent()
        controller.showPhotoPreview("camera", 42L)
        runCurrent()
        assertEquals(listOf(42L, 43L), connection.screenPreviewRequests)
        assertNull(controller.photoPreview.value!!.image)
        assertFalse(controller.photoPreview.value!!.loading)
        val capture =
            groupCameraPhotos(registry.get("camera")!!.wifiRemote.photoBrowser.photos).single()
        assertEquals(
            connection.thumbnailImage,
            controller.thumbnails.value[capture.thumbnail.handle]
        )
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.failed)
        controller.closeAndJoin()
    }

    @Test
    fun jpegCopiesAndOriginalsHaveIndependentSavedStateAndRejectUnsupportedConversions() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection().apply {
            photos = listOf(
                WifiCameraPhoto(42, "ONE.HIF", 100, "image/heif", ""),
                WifiCameraPhoto(43, "TWO.JPG", 100, "image/jpeg", ""),
            )
            downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 43, WifiPhotoDownloadFormat.Jpeg)
        assertEquals(0, connection.downloads)
        controller.downloadPhoto("camera", 42, WifiPhotoDownloadFormat.Jpeg)
        runCurrent()
        controller.downloadPhoto("camera", 42, WifiPhotoDownloadFormat.Jpeg)
        runCurrent()
        assertEquals(1, connection.downloads)
        controller.downloadPhoto("camera", 42)
        runCurrent()
        assertEquals(listOf(WifiPhotoDownloadFormat.Jpeg, WifiPhotoDownloadFormat.Original), connection.downloadedFormats)
        assertEquals(setOf(originalFile(42), WifiPhotoDownload(42, WifiPhotoDownloadFormat.Jpeg)),
            registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.closeAndJoin()

        connection.canConvertHeif = false
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 42, WifiPhotoDownloadFormat.Jpeg)
        runCurrent()
        assertEquals(2, connection.downloads)
        controller.closeAndJoin()
    }

    @Test
    fun explicitRedownloadBypassesSavedFilterButNormalDownloadDoesNot() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection().apply {
            photos = listOf(WifiCameraPhoto(42, "ONE.JPG", 100, "image/jpeg", ""))
            downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos("camera", listOf(originalFile(42)))
        runCurrent()
        controller.downloadPhotos("camera", listOf(originalFile(42)))
        runCurrent()
        assertEquals(1, connection.downloads)
        controller.redownloadPhotos("camera", listOf(originalFile(42)))
        runCurrent()
        assertEquals(2, connection.downloads)
        assertEquals(setOf(originalFile(42)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.closeAndJoin()
    }

    @Test
    fun batchDownloadsRunSequentiallyAndTrackProgressAcrossConversions() = runTest {
        val registry = CameraSessionRegistry()
        val connection = batchConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val batch = listOf(
            originalFile(43),
            WifiPhotoDownload(42, WifiPhotoDownloadFormat.Jpeg),
            originalFile(44)
        )
        controller.downloadPhotos(
            "camera", batch + listOf(
                batch.first(), originalFile(999),
                originalFile(45), WifiPhotoDownload(44, WifiPhotoDownloadFormat.Jpeg)
            )
        )
        runCurrent()
        assertEquals(listOf(43L), connection.downloadedHandles)
        assertEquals(3, registry.get("camera")!!.wifiRemote.imageTransfer.totalFiles)
        controller.downloadPhotos("camera", batch)
        controller.leavePhotoBrowser("camera")
        runCurrent()
        assertEquals(1, connection.downloads)
        assertTrue(connection.browsing)

        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        val converting = registry.get("camera")!!.wifiRemote.imageTransfer
        assertEquals(1, converting.completedFiles)
        assertEquals(3, converting.totalFiles)
        assertEquals(WifiImageTransferStatus.Converting, converting.status)
        assertTrue(converting.busy)
        assertEquals(listOf(43L, 42L), connection.downloadedHandles)
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertEquals(2, registry.get("camera")!!.wifiRemote.imageTransfer.completedFiles)
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        val finished = registry.get("camera")!!.wifiRemote
        assertEquals(WifiImageTransferStatus.Saved, finished.imageTransfer.status)
        assertEquals(3, finished.imageTransfer.completedFiles)
        assertEquals(batch.toSet(), finished.photoBrowser.savedDownloads)
        controller.downloadPhotos("camera", batch)
        runCurrent()
        assertEquals(3, connection.downloads)
        controller.closeAndJoin()
    }

    @Test
    fun cancellingBatchKeepsCompletedFilesAndRetrySkipsThem() = runTest {
        val registry = CameraSessionRegistry()
        val connection = batchConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val batch = listOf(originalFile(42), originalFile(43), originalFile(44))
        controller.downloadPhotos("camera", batch)
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        controller.cancelPhotoOperation("camera")
        runCurrent()
        val cancelled = registry.get("camera")!!.wifiRemote
        assertEquals(WifiImageTransferStatus.Cancelled, cancelled.imageTransfer.status)
        assertEquals(1, cancelled.imageTransfer.completedFiles)
        assertEquals(3, cancelled.imageTransfer.totalFiles)
        assertEquals(setOf(batch.first()), cancelled.photoBrowser.savedDownloads)
        assertEquals(listOf(42L, 43L), connection.downloadedHandles)
        assertEquals("CAMERA", controller.owner.value)

        controller.downloadPhotos("camera", batch)
        runCurrent()
        assertEquals(2, registry.get("camera")!!.wifiRemote.imageTransfer.totalFiles)
        repeat(2) {
            connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
        }
        assertEquals(listOf(42L, 43L, 43L, 44L), connection.downloadedHandles)
        assertEquals(batch.toSet(), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.closeAndJoin()
    }

    @Test
    fun cancellationAfterSavingAFileDoesNotStartTheNextDownload() = runTest {
        val registry = CameraSessionRegistry()
        val connection = batchConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        connection.afterDownload = { controller.cancelPhotoOperation("camera") }
        controller.downloadPhotos("camera", listOf(originalFile(42), originalFile(43)))
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        val cancelled = registry.get("camera")!!.wifiRemote
        assertEquals(listOf(42L), connection.downloadedHandles)
        assertEquals(setOf(originalFile(42)), cancelled.photoBrowser.savedDownloads)
        assertEquals(1, cancelled.imageTransfer.completedFiles)
        assertEquals(WifiImageTransferStatus.Cancelled, cancelled.imageTransfer.status)
        controller.closeAndJoin()
    }

    @Test
    fun failedConversionStopsTheBatchWithoutLosingCompletedFiles() = runTest {
        val registry = CameraSessionRegistry()
        val connection = batchConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos(
            "camera", listOf(
                originalFile(43),
                WifiPhotoDownload(42, WifiPhotoDownloadFormat.Jpeg), originalFile(44)
            )
        )
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.ConversionFailed))
        runCurrent()
        val failed = registry.get("camera")!!.wifiRemote
        assertEquals(WifiImageTransferStatus.ConversionFailed, failed.imageTransfer.status)
        assertEquals(1, failed.imageTransfer.completedFiles)
        assertEquals(3, failed.imageTransfer.totalFiles)
        assertEquals(setOf(originalFile(43)), failed.photoBrowser.savedDownloads)
        assertEquals(listOf(43L, 42L), connection.downloadedHandles)
        assertFalse(failed.imageTransfer.busy)
        controller.closeAndJoin()
    }

    @Test
    fun selectionGroupsPairsAndBackClearsSelectionBeforeLeavingGallery() = runTest {
        val connection = batchConnection()
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        model.togglePhotoSelection("one")
        assertTrue(model.selectedPhotoIds.isEmpty())
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("one")
        model.togglePhotoSelection("two")
        model.togglePhotoSelection("missing")
        assertEquals(setOf("one", "two"), model.selectedPhotoIds)
        model.reconcilePhotoSelection()
        assertEquals(
            setOf("one", "two"),
            model.selectedPhotoIds,
            "Recreating the screen preserves selection"
        )
        model.togglePhotoSelection("one")
        assertEquals(setOf("two"), model.selectedPhotoIds)
        // Selections survive paging or partial page changes within one catalog generation.
        val current = registry.get("camera")!!.wifiRemote
        registry.updateWifiRemote(
            "camera", current.copy(
                photoBrowser = current.photoBrowser.copy(
                    photos = current.photoBrowser.photos.filterNot { it.captureId == "two" })
            )
        )
        model.reconcilePhotoSelection()
        assertEquals(setOf("two"), model.selectedPhotoIds, "Paging away must keep selection")
        registry.updateWifiRemote("camera", current)
        // A catalog refresh bumps the browser generation and invalidates the selection.
        openFirstDay(controller)
        model.reconcilePhotoSelection()
        assertTrue(model.selectedPhotoIds.isEmpty(), "Refreshed catalog invalidates selection")
        listOf("one", "two", "file:45").forEach(model::togglePhotoSelection)
        assertEquals(setOf("one", "two", "file:45"), model.selectedPhotoIds)
        controller.downloadPhoto("camera", 42)
        runCurrent()
        model.togglePhotoSelection("one")
        assertEquals(3, model.selectedPhotoIds.size, "Selection stays stable while downloading")
        controller.cancelPhotoOperation("camera")
        runCurrent()
        model.navigateBack { error("Selection must not exit remote shooting") }
        assertTrue(model.confirmClearSelectionBack)
        model.confirmClearSelectionAndBack()
        runCurrent()
        assertTrue(model.selectedPhotoIds.isEmpty())
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        model.navigateBack { error("Gallery must return to live view") }
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        controller.closeAndJoin()
    }

    @Test
    fun crossDaySelectionDownloadsOneUnifiedBatch() = runTest {
        val registry = CameraSessionRegistry()
        val connection = twoDayConnection().apply {
            downloadResults = Channel(Channel.UNLIMITED)
            // Unified batch (6 Saved), partial-failure retry run (Saved, Failed), and
            // the one remaining retry item.
            repeat(6) { downloadResults?.trySend(WifiImageTransferState(WifiImageTransferStatus.Saved)) }
            downloadResults?.trySend(WifiImageTransferState(WifiImageTransferStatus.Saved))
            downloadResults?.trySend(WifiImageTransferState(WifiImageTransferStatus.Failed))
            downloadResults?.trySend(WifiImageTransferState(WifiImageTransferStatus.Saved))
        }
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        val day2First = 4L // first JPG handle on 2024-05-01 (photo:2)
        // The download request must be derived from the selection, never hand-picked.
        fun selectedBatch() = model.selectedPhotos.values
            .flatMap { capture -> capture.files.map { originalFile(it.handle) } }
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        // Select on day 1…
        model.togglePhotoSelection("photo:0")
        assertEquals(setOf("photo:0"), model.selectedPhotoIds)
        // …switch to day 2, the selection survives…
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        model.reconcilePhotoSelection()
        assertEquals(setOf("photo:0"), model.selectedPhotoIds, "Switching days must keep selections")
        // …select on day 2, union with the other day…
        model.togglePhotoSelection("photo:2")
        model.togglePhotoSelection("photo:3")
        assertEquals(
            setOf("photo:0", "photo:2", "photo:3"),
            model.selectedPhotoIds,
            "Selections on the current day union with selections made on other days"
        )
        // …deselecting on the current day keeps other days selected.
        model.togglePhotoSelection("photo:2")
        assertFalse("photo:2" in model.selectedPhotoIds)
        assertTrue("photo:0" in model.selectedPhotoIds)
        model.togglePhotoSelection("photo:2")
        // Return to day 1 and download the mixed JPG+ARW batch from both days at once.
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        model.reconcilePhotoSelection()
        assertTrue("photo:0" in model.selectedPhotoIds && "photo:2" in model.selectedPhotoIds)
        val batch = selectedBatch()
        // Insertion order: photo:0, then photo:3, then photo:2 (toggled off/on re-appends at the end).
        assertEquals(
            listOf(0L, 1L, day2First + 2, day2First + 3, day2First, day2First + 1),
            batch.map { it.handle },
            "The download batch mirrors the selection's insertion order across days"
        )
        controller.downloadPhotos("camera", batch)
        runCurrent()
        assertEquals(
            listOf(0L, 1L, day2First + 2, day2First + 3, day2First, day2First + 1),
            connection.downloadedHandles,
            "Batch downloads files from every selected day, not just the visible one"
        )
        assertEquals(
            setOf(
                originalFile(0L), originalFile(1L),
                originalFile(day2First), originalFile(day2First + 1),
                originalFile(day2First + 2), originalFile(day2First + 3)
            ),
            registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads
        )
        // A refresh starts a new generation: saved markers and selections are invalidated…
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        model.reconcilePhotoSelection()
        assertTrue(model.selectedPhotoIds.isEmpty(), "Refreshed catalog invalidates selection")
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
        controller.clearPhotoTransferResult("camera")
        assertEquals(
            WifiImageTransferStatus.Idle,
            registry.get("camera")!!.wifiRemote.imageTransfer.status
        )
        // …and stale day-2 handles from the older catalog cannot be submitted.
        controller.downloadPhotos("camera", listOf(originalFile(day2First + 2), originalFile(day2First + 3)))
        runCurrent()
        assertEquals(
            listOf(0L, 1L, day2First + 2, day2First + 3, day2First, day2First + 1),
            connection.downloadedHandles,
            "Stale handles from an older catalog generation must not download"
        )
        assertEquals(
            WifiImageTransferStatus.Idle,
            registry.get("camera")!!.wifiRemote.imageTransfer.status,
            "A dropped stale request must not even start a transfer"
        )
        // A partial failure stops the batch and marks only the finished files as saved…
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        model.reconcilePhotoSelection()
        model.clearPhotoSelection()
        model.togglePhotoSelection("photo:2")
        val retryBatch = selectedBatch()
        assertEquals(listOf(day2First, day2First + 1), retryBatch.map { it.handle })
        controller.downloadPhotos("camera", retryBatch)
        runCurrent()
        assertEquals(
            listOf(0L, 1L, day2First + 2, day2First + 3, day2First, day2First + 1, day2First, day2First + 1),
            connection.downloadedHandles,
            "A failing download is attempted but not recorded as saved"
        )
        assertEquals(
            WifiImageTransferStatus.Failed,
            registry.get("camera")!!.wifiRemote.imageTransfer.status
        )
        assertEquals(
            setOf(originalFile(day2First)),
            registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads,
            "Only the item that finished before the failure is marked saved"
        )
        // …and a retry only submits what is still unsaved.
        controller.downloadPhotos("camera", retryBatch)
        runCurrent()
        assertEquals(
            listOf(0L, 1L, day2First + 2, day2First + 3, day2First, day2First + 1, day2First, day2First + 1, day2First + 1),
            connection.downloadedHandles,
            "Retrying the batch re-downloads only the failed item"
        )
        assertEquals(
            setOf(originalFile(day2First), originalFile(day2First + 1)),
            registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads
        )
        controller.closeAndJoin()
    }

    @Test
    fun disconnectAbortsDownloadBeforeLeavingBrowseModeAndTurningOffWifi() = runTest {
        val connection = Connection().apply { shutdownEnabled = true }
        val controller = WifiRemoteController(
            backgroundScope,
            CameraSessionRegistry(),
            { _, _ -> connection },
            {},
            {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 42L)
        runCurrent()
        controller.closeAndJoin()
        assertEquals(
            listOf("download", "browse-close", "wifi-off", "connection"),
            connection.cleanup.takeLast(4)
        )
        assertTrue(controller.thumbnails.value.isEmpty())
    }

    @Test
    fun cancelledDownloadKeepsConnectionAndFailedModeExitDoesNotRestartPreview() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 42L)
        runCurrent()
        controller.cancelPhotoOperation("camera")
        runCurrent()
        assertEquals(
            WifiImageTransferStatus.Cancelled,
            registry.get("camera")?.wifiRemote?.imageTransfer?.status
        )
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")?.wifiRemote?.phase)
        connection.failBrowserExit = true
        controller.leavePhotoBrowser("camera")
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.failed)
        controller.capture("camera")
        assertEquals(0, connection.captures)
        connection.failBrowserExit = false
        controller.closeAndJoin()
        assertEquals(1, connection.cleanup.count { it == "preview" })
    }

    @Test
    fun browseOnlyAutoOpensBrowserOnceAndBackDisconnects() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller).apply { browseOnly = true }
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(model.visit, "127.0.0.1"))
        runCurrent()
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")?.wifiRemote?.phase)
        // The screen effect auto-enters the browser exactly once per connection.
        model.maybeAutoEnterBrowser()
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        // Leaving the browser deliberately must not re-open it — that was the
        // browse-only trap door with no way out.
        controller.leavePhotoBrowser("camera")
        runCurrent()
        model.reconcilePhotoSelection()
        model.maybeAutoEnterBrowser()
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        // Back navigation with the browser open disconnects the session and returns to
        // the caller (device page) instead of stranding the user on a live-view-less
        // Ready screen or an intermediate "connect" page.
        var exits = 0
        controller.browseDates("camera")
        runCurrent()
        model.maybeAutoEnterBrowser()
        try {
            model.navigateBack { exits++ }
            assertEquals(1, exits, "Browse-only back must also leave the screen")
            // Back itself must have started teardown immediately — a Closing phase
            // here proves it, without any closeAndJoin()/disconnect() call that
            // would disconnect on its own and mask a broken Back path.
            assertEquals(
                WifiRemotePhase.Closing,
                registry.get("camera")?.wifiRemote?.phase,
                "Back in browse-only must trigger disconnect right away"
            )
            // Drive only the scheduler: the runSession finally block must finish the
            // cleanup (prepareToDisconnect → close → Idle) and the registry entry
            // must vanish without any further disconnect call.
            runCurrent()
            assertNull(
                registry.get("camera"),
                "Back in browse-only disconnects and fully cleans up the session"
            )
        } finally {
            controller.closeAndJoin()
        }
    }

    @Test
    fun browseOnlyReconnectAfterCleanupAutoEntersBrowserAgain() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller).apply { browseOnly = true }
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(model.visit, "127.0.0.1"))
        runCurrent()
        model.maybeAutoEnterBrowser()
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        controller.disconnect("camera")
        controller.closeAndJoin()
        // After cleanup the registry entry is gone; the Compose effect only ever
        // observes this null state (same effect keys on reconnect — no transition
        // state in between). maybeAutoEnterBrowser called at null must reset the
        // once-flag, or the next connection never auto-enters.
        assertNull(registry.get("camera"))
        model.maybeAutoEnterBrowser()
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(model.visit, "127.0.0.1"))
        runCurrent()
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")?.wifiRemote?.phase)
        model.maybeAutoEnterBrowser()
        runCurrent()
        assertTrue(
            registry.get("camera")!!.wifiRemote.photoBrowser.open,
            "A fresh connection after null-cleanup must auto-enter the browser again"
        )
        // And Back on the reconnected session still disconnects and leaves the screen.
        var exits = 0
        try {
            model.navigateBack { exits++ }
            assertEquals(1, exits, "Browse-only back must also leave the screen")
            assertEquals(WifiRemotePhase.Closing, registry.get("camera")?.wifiRemote?.phase)
            runCurrent()
            assertNull(registry.get("camera"))
        } finally {
            controller.closeAndJoin()
        }
    }

    @Test
    fun nonBrowseOnlyBackLeavesBrowserWithoutDisconnecting() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller).apply { browseOnly = false }
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        // Outside browse-only, Back leaves the photo browser and keeps the
        // remote-shooting session alive; the screen is not exited either.
        model.navigateBack { error("Back must leave the browser, not exit the screen") }
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")?.wifiRemote?.phase)
        controller.closeAndJoin()
    }

    @Test
    fun expiredBatchReportsCatalogChangedAndDownloadsNothing() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos("camera", listOf(originalFile(0)))
        // A refreshed photo list bumps the generation while the batch is queued.
        registry.updateWifiRemote(
            "camera",
            registry.get("camera")!!.wifiRemote.copy(
                photoBrowser = registry.get("camera")!!.wifiRemote.photoBrowser.copy(
                    browserGeneration = registry.get("camera")!!.wifiRemote.photoBrowser.browserGeneration + 1
                )
            )
        )
        runCurrent()
        val transfer = registry.get("camera")!!.wifiRemote.imageTransfer
        assertEquals(WifiImageTransferStatus.Failed, transfer.status)
        assertEquals(WifiTransferFailureReason.CatalogChanged, transfer.failureReason)
        assertTrue(connection.downloadedHandles.isEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun batchPhotoTimeoutReportsTimeoutReason() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.failDownloadWith = timeoutException()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos("camera", listOf(originalFile(0)))
        runCurrent()
        val transfer = registry.get("camera")!!.wifiRemote.imageTransfer
        assertEquals(WifiImageTransferStatus.Failed, transfer.status)
        assertEquals(WifiTransferFailureReason.Timeout, transfer.failureReason)
        controller.closeAndJoin()
    }

    @Test
    fun batchPhotoCrashReportsUnknownReason() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.failDownloadWith = IllegalStateException("boom")
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos("camera", listOf(originalFile(0), originalFile(2)))
        runCurrent()
        val state = registry.get("camera")!!.wifiRemote
        assertEquals(WifiImageTransferStatus.Failed, state.imageTransfer.status)
        assertEquals(WifiTransferFailureReason.Unknown, state.imageTransfer.failureReason)
        assertTrue(state.photoBrowser.failed)
        // Stop-at-first-failure: the second selected photo was never attempted.
        assertEquals(1, connection.downloads)
        assertTrue(connection.downloadedHandles.isEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun batchStopsAtFirstCommunicationFailureKeepingItsReason() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        val downloadResults = Channel<WifiImageTransferState>(Channel.UNLIMITED)
        connection.downloadResults = downloadResults
        // A transport-level failure (e.g. single-command timeout) surfaces as a Failed
        // state carrying its reason — not as a thrown exception.
        downloadResults.trySend(
            WifiImageTransferState(
                WifiImageTransferStatus.Failed,
                failureReason = WifiTransferFailureReason.Timeout
            )
        )
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos("camera", listOf(originalFile(0), originalFile(2)))
        runCurrent()
        val transfer = registry.get("camera")!!.wifiRemote.imageTransfer
        assertEquals(WifiImageTransferStatus.Failed, transfer.status)
        assertEquals(WifiTransferFailureReason.Timeout, transfer.failureReason)
        // Stop-at-first-failure: the second selected photo was never attempted.
        assertEquals(1, connection.downloads)
        controller.closeAndJoin()
    }

    private suspend fun timeoutException(): TimeoutCancellationException =
        try {
            withTimeout(1.milliseconds) { awaitCancellation() }
            error("unreachable")
        } catch (exception: TimeoutCancellationException) {
            exception
        }

    @Test
    fun floatingDownloadInJpegOnlyModeStartsThePlanAndRemembersTheSummary() = runTest {
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> pagedConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("photo:0")
        model.togglePhotoSelection("photo:1")
        val state = registry.get("camera")!!.wifiRemote
        val started = mutableListOf<List<WifiPhotoDownload>>()

        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, state) { started += it }

        // One JPG per capture, never the RAW companions.
        assertEquals(listOf(listOf(originalFile(0), originalFile(2))), started)
        assertEquals(2, model.batchSummary?.downloaded)
        // The selection remains until the submitted download succeeds.
        assertEquals(setOf("photo:0", "photo:1"), model.selectedPhotoIds)
        controller.closeAndJoin()
    }

    @Test
    fun floatingDownloadInOriginalModeDownloadsEveryOriginalFileWithoutAsking() = runTest {
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> pagedConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("photo:0")
        model.togglePhotoSelection("photo:1")
        val state = registry.get("camera")!!.wifiRemote
        val started = mutableListOf<List<WifiPhotoDownload>>()

        model.requestBatchDownload(WifiFormatPolicy.Original, state) { started += it }

        // The settings' format decides: no format sheet, JPG + RAW of every selected capture.
        assertEquals(
            listOf(listOf(originalFile(0), originalFile(1), originalFile(2), originalFile(3))),
            started
        )
        assertEquals(WifiBatchSummary(4, emptyMap()), model.batchSummary)
        assertEquals(setOf("photo:0", "photo:1"), model.selectedPhotoIds)
        controller.closeAndJoin()
    }

    @Test
    fun floatingDownloadWithNothingSelectedDoesNothing() = runTest {
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> pagedConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val state = registry.get("camera")!!.wifiRemote
        var started = 0

        // No selection at all.
        model.requestBatchDownload(WifiFormatPolicy.Original, state) { started++ }
        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, state) { started++ }

        assertEquals(0, started)
        assertNull(model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun topBarDisconnectEndsTheSessionDropsTheSelectionAndLeavesTheScreen() = runTest {
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> pagedConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        assertTrue(controller.reuseVisit(model.visit))
        openFirstDay(controller)
        model.togglePhotoSelection("photo:0")
        var exits = 0

        model.disconnectAndExit { exits++ }

        assertEquals(1, exits)
        assertTrue(model.selectedPhotoIds.isEmpty())
        assertEquals(WifiRemotePhase.Closing, registry.get("camera")?.wifiRemote?.phase)
        runCurrent()
        assertNull(registry.get("camera"))
        controller.closeAndJoin()
    }

    // ---- Batched, non-blocking thumbnail loading ----

    private fun thumbHandle(index: Int) = index * 2L + 1 // RAW is the grid thumbnail of a JPG+ARW capture

    @Test
    fun catalogEndsLoadingBeforeThumbnailsAndTheyArriveInSmallBatches() = runTest {
        val connection = pagedConnection()
        connection.thumbnailImage = PreviewBitmap(160, 120)
        val stall = CompletableDeferred<Unit>()
        connection.thumbnailHook = { handle ->
            if (handle == thumbHandle(THUMBNAIL_BATCH_SIZE)) stall.await()
        }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertFalse(browser.loading, "the grid is usable as soon as the day is in")
        assertFalse(browser.failed)
        assertEquals(pageSize + 2, groupCameraPhotos(browser.photos).size)
        controller.requestThumbnails(
            "camera", browser.pageRevision,
            (0 until pageSize).map { "photo:$it" }, emptyList(),
        )
        runCurrent()
        assertEquals(
            THUMBNAIL_BATCH_SIZE, controller.thumbnails.value.size,
            "the first batch is already on screen while the second is still being fetched"
        )
        assertEquals((0 until THUMBNAIL_BATCH_SIZE).map(::thumbHandle).toSet(), controller.thumbnails.value.keys)
        stall.complete(Unit)
        runCurrent()
        assertEquals(pageSize, controller.thumbnails.value.size)
        assertEquals((0 until pageSize).map(::thumbHandle), connection.thumbnailRequests)
        controller.closeAndJoin()
    }

    @Test
    fun aFailedOrMissingThumbnailOnlyAffectsItself() = runTest {
        val connection = pagedConnection()
        connection.thumbnailImage = PreviewBitmap(160, 120)
        connection.throwingThumbnails += thumbHandle(3)
        connection.missingThumbnails += thumbHandle(5)
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val rev = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev, (0 until pageSize).map { "photo:$it" }, emptyList())
        runCurrent()
        val expected = (0 until pageSize).filter { it != 3 && it != 5 }.map(::thumbHandle).toSet()
        assertEquals(expected, controller.thumbnails.value.keys)
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertFalse(browser.failed, "a thumbnail problem must not fail the day")
        assertFalse(browser.loading)
        assertEquals(pageSize, connection.thumbnailRequests.size, "failed ones are not retried in a loop")
        controller.closeAndJoin()
    }

    @Test
    fun changingDayCancelsTheLoaderAndStopsFetchingTheOldDay() = runTest {
        val connection = twoDayConnection()
        connection.thumbnailImage = PreviewBitmap(160, 120)
        val never = CompletableDeferred<Unit>()
        connection.thumbnailHook = { handle ->
            if (handle == thumbHandle(1)) never.await()
        }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        val rev1 = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev1, listOf("photo:0", "photo:1"), emptyList())
        runCurrent()
        val requestsBefore = connection.thumbnailRequests.size
        assertEquals(2, requestsBefore)
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        val rev2 = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev2, listOf("photo:2", "photo:3"), emptyList())
        runCurrent()
        val later = connection.thumbnailRequests.drop(requestsBefore)
        assertEquals(listOf(thumbHandle(2), thumbHandle(3)), later,
            "only the new day's thumbnails are fetched after the switch")
        assertEquals(setOf(thumbHandle(2), thumbHandle(3)), controller.thumbnails.value.keys)
        controller.closeAndJoin()
    }

    @Test
    fun aDownloadPausesThumbnailLoadingAndItResumesAfterwards() = runTest {
        val connection = pagedConnection()
        connection.thumbnailImage = PreviewBitmap(160, 120)
        val stall = CompletableDeferred<Unit>()
        connection.thumbnailHook = { handle ->
            if (handle == thumbHandle(THUMBNAIL_BATCH_SIZE)) stall.await()
        }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val rev = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev, (0 until pageSize).map { "photo:$it" }, emptyList())
        runCurrent()
        controller.downloadPhoto("camera", 0L)
        runCurrent()
        stall.complete(Unit) // the request in flight finishes, nothing new may start
        runCurrent()
        assertEquals(1, connection.downloads)
        assertEquals(THUMBNAIL_BATCH_SIZE + 1, connection.thumbnailRequests.size,
            "no thumbnail competes with the running download")
        connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertEquals(pageSize, connection.thumbnailRequests.size)
        assertEquals(pageSize, controller.thumbnails.value.size)
        controller.closeAndJoin()
    }

    // ---- Viewport-driven thumbnails of a date page ----

    private fun photoIds(range: IntRange) = range.map { "photo:$it" }

    /** A controller already showing page 0 of the (single, "unknown") day of [pagedConnection]. */
    private suspend fun kotlinx.coroutines.test.TestScope.dayController(
        connection: Connection, registry: CameraSessionRegistry = CameraSessionRegistry()
    ): WifiRemoteController {
        connection.thumbnailImage = PreviewBitmap(160, 120)
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", UNKNOWN_DATE_KEY)
        runCurrent()
        return controller
    }

    private fun CameraSessionRegistry.revision() = get("camera")!!.wifiRemote.photoBrowser.pageRevision

    @Test
    fun aLongDayKeepsTheThumbnailCacheBoundedAndRefetchesEvictedTilesWhenScrolledBack() = runTest {
        val maxItems = (THUMBNAIL_CACHE_BYTES / (640 * 640 * 4)).toInt()
        val count = maxItems + 40
        val connection = Connection().apply {
            photos = (0 until count).map { WifiCameraPhoto(it.toLong(), "$it.JPG", 100, "image/jpeg", "", captureId = "p:$it") }
        }
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        connection.thumbnailImage = PreviewBitmap(640, 640)
        // Scroll through the whole day one 12-tile viewport at a time.
        for (start in 0 until count step THUMBNAIL_BATCH_SIZE) {
            val visible = (start until minOf(start + THUMBNAIL_BATCH_SIZE, count)).map { "p:$it" }
            controller.requestThumbnails("camera", registry.revision(), visible, emptyList())
            runCurrent()
        }
        assertEquals(count, connection.thumbnailRequests.size, "every tile was fetched once, serially")
        assertEquals(maxItems, controller.thumbnails.value.size, "the cache stays bounded")
        assertFalse(0L in controller.thumbnails.value, "the oldest tiles were dropped")
        assertTrue((count - 1).toLong() in controller.thumbnails.value, "the current viewport is kept")
        // Scrolling back asks for the dropped tile again instead of leaving a dead placeholder.
        controller.requestThumbnails("camera", registry.revision(), listOf("p:0"), emptyList())
        runCurrent()
        assertEquals(0L, connection.thumbnailRequests.last())
        assertTrue(0L in controller.thumbnails.value)
        controller.closeAndJoin()
    }

    /** Collects dispatched work until the test drains it, so "queued but not yet run" is observable. */
    private class ManualDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()
        val pending get() = queue.size
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queue.addLast(block) }
        fun drain() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    private class DiagnosticsProbe {
        val dispatcher = ManualDispatcher()
        var scans = 0
        var failWith: Exception? = null
        val scan: (IntArray, Int, Int, () -> Unit) -> LetterboxBarCounts = { _, _, _, _ ->
            scans++
            failWith?.let { throw it }
            LetterboxBarCounts(0, 0, 0, 0)
        }
    }

    private suspend fun TestScope.probedDayController(
        connection: Connection, registry: CameraSessionRegistry, probe: DiagnosticsProbe,
        dateKey: String = UNKNOWN_DATE_KEY,
    ): WifiRemoteController {
        connection.thumbnailImage = PreviewBitmap(160, 120)
        val controller = WifiRemoteController(
            backgroundScope, registry, { _, _ -> connection }, {}, {},
            diagnosticsDispatcher = probe.dispatcher, letterboxScan = probe.scan,
        )
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", dateKey)
        runCurrent()
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        val visibleIds = groupCameraPhotos(browser.photos).take(6).map { it.id }
        controller.requestThumbnails("camera", browser.pageRevision, visibleIds, emptyList())
        runCurrent()
        return controller
    }

    @Test
    fun letterboxDiagnosticsScanTheFirstThreeThumbnailsOfAPage() = runTest {
        val probe = DiagnosticsProbe()
        val controller = probedDayController(pagedConnection(), CameraSessionRegistry(), probe)
        probe.dispatcher.drain()
        runCurrent()
        assertEquals(3, probe.scans, "control: a live session does scan (so the cancel test is not vacuous)")
        controller.closeAndJoin()
    }

    @Test
    fun aQueuedLetterboxScanDiesWithTheSessionInsteadOfOutlivingIt() = runTest {
        val probe = DiagnosticsProbe()
        val controller = probedDayController(pagedConnection(), CameraSessionRegistry(), probe)
        assertEquals(0, probe.scans, "the scans are still queued behind the diagnostics dispatcher")
        controller.disconnect("camera")
        runCurrent()
        // Ending the session never waits for a scan that has not even been scheduled yet.
        assertNull(controller.owner.value)
        probe.dispatcher.drain() // the dispatcher finally gets to them: they must see the cancellation
        runCurrent()
        assertEquals(0, probe.scans, "no diagnostics after the session ended")
    }

    @Test
    fun changingDaysCancelsQueuedScansWithoutEndingTheReadySession() = runTest {
        val probe = DiagnosticsProbe()
        val registry = CameraSessionRegistry()
        val controller = probedDayController(datedConnection(), registry, probe, "2024-05-01")
        val oldBrowser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals(1, probe.dispatcher.pending)
        assertEquals(0, probe.scans)

        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        val state = registry.get("camera")!!.wifiRemote
        assertEquals(WifiRemotePhase.Ready, state.phase)
        assertEquals("2024-05-02", state.photoBrowser.dateKey)
        assertEquals(oldBrowser.browserGeneration, state.photoBrowser.browserGeneration)
        assertTrue(state.photoBrowser.pageRevision > oldBrowser.pageRevision)
        probe.dispatcher.drain()
        assertEquals(0, probe.scans)

        controller.requestThumbnails("camera", registry.revision(), listOf("b"), emptyList())
        runCurrent()
        probe.dispatcher.drain()
        assertEquals(1, probe.scans, "the current day still schedules diagnostics")
        controller.closeAndJoin()
    }

    @Test
    fun refreshingTheCatalogCancelsQueuedScansWithoutEndingTheReadySession() = runTest {
        val probe = DiagnosticsProbe()
        val registry = CameraSessionRegistry()
        val controller = probedDayController(pagedConnection(), registry, probe)
        val oldBrowser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals(3, probe.dispatcher.pending)
        assertEquals(0, probe.scans)

        controller.browseDates("camera")
        runCurrent()
        val state = registry.get("camera")!!.wifiRemote
        assertEquals(WifiRemotePhase.Ready, state.phase)
        assertNull(state.photoBrowser.dateKey)
        assertTrue(state.photoBrowser.browserGeneration > oldBrowser.browserGeneration)
        probe.dispatcher.drain()
        assertEquals(0, probe.scans)
        controller.closeAndJoin()
    }

    @Test
    fun aFailingLetterboxScanIsLoggedAndNeverFailsTheLoaderOrTheSession() = runTest {
        val probe = DiagnosticsProbe().apply { failWith = IllegalStateException("pixels unavailable") }
        val registry = CameraSessionRegistry()
        val controller = probedDayController(pagedConnection(), registry, probe)
        probe.dispatcher.drain()
        runCurrent()
        assertEquals(3, probe.scans)
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        assertEquals(6, controller.thumbnails.value.size, "the loader kept serving the demand")
        controller.requestThumbnails("camera", registry.revision(), photoIds(6..8), emptyList())
        runCurrent()
        assertEquals(9, controller.thumbnails.value.size)
        controller.closeAndJoin()
    }

    @Test
    fun aDayPageFetchesNothingUntilTheViewportIsReportedThenVisibleBeforeMargin() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        assertTrue(connection.thumbnailRequests.isEmpty(), "no demand, no camera traffic")
        assertFalse(controller.thumbnailsLoading.value)
        controller.requestThumbnails("camera", registry.revision(), photoIds(5..8), photoIds(9..25) + photoIds(0..4))
        runCurrent()
        assertEquals(
            (5..25).map(::thumbHandle) + (0..4).map(::thumbHandle), connection.thumbnailRequests,
            "visible first, then the margin; nothing outside the demand"
        )
        assertFalse(controller.thumbnailsLoading.value, "idle again once the demand is served")
        assertEquals(26, controller.thumbnails.value.size)
        controller.closeAndJoin()
    }

    @Test
    fun demandForAnotherPageRevisionIsIgnored() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        controller.requestThumbnails("camera", registry.revision() - 1, photoIds(0..3), emptyList())
        runCurrent()
        assertTrue(connection.thumbnailRequests.isEmpty(), "a late layout of an earlier page cannot steer this one")
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..1), emptyList())
        runCurrent()
        assertEquals(listOf(thumbHandle(0), thumbHandle(1)), connection.thumbnailRequests)
        controller.closeAndJoin()
    }

    @Test
    fun scrollingAwayDropsUnstartedTargetsButNeverCancelsTheRequestInFlight() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val stall = CompletableDeferred<Unit>()
        connection.thumbnailHook = { handle -> if (handle == thumbHandle(2)) stall.await() }
        val controller = dayController(connection, registry)
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..2), photoIds(3..20))
        runCurrent()
        assertTrue(controller.thumbnailsLoading.value, "the current demand has pending work")
        assertEquals(listOf(0, 1, 2).map(::thumbHandle), connection.thumbnailRequests)
        controller.requestThumbnails("camera", registry.revision(), photoIds(50..51), emptyList())
        runCurrent()
        assertEquals(3, connection.thumbnailRequests.size, "the in-flight request is left alone")
        stall.complete(Unit)
        runCurrent()
        assertEquals(
            listOf(0, 1, 2, 50, 51).map(::thumbHandle), connection.thumbnailRequests,
            "the rest of the old batch is no longer wanted"
        )
        assertTrue(thumbHandle(2) in controller.thumbnails.value, "what was in flight still arrives")
        assertFalse(controller.thumbnailsLoading.value)
        controller.closeAndJoin()
    }

    @Test
    fun cachedThumbnailsAreNotRefetchedAndFailuresAreNotRetriedUntilTheNextLoad() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        connection.throwingThumbnails += thumbHandle(1)
        val controller = dayController(connection, registry)
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..2), emptyList())
        runCurrent()
        assertEquals(listOf(0, 1, 2).map(::thumbHandle), connection.thumbnailRequests)
        // The same viewport again, and a viewport that overlaps it: only genuinely new captures are asked for.
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..2), emptyList())
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..3), emptyList())
        runCurrent()
        assertEquals(listOf(0, 1, 2, 3).map(::thumbHandle), connection.thumbnailRequests)
        assertFalse(thumbHandle(1) in controller.thumbnails.value)
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.failed, "a thumbnail problem is not a page failure")
        assertFalse(controller.thumbnailsLoading.value, "no hot loop on the failed one")
        controller.closeAndJoin()
    }

    @Test
    fun aDownloadPausesDemandLoadingAndItResumes() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        controller.downloadPhoto("camera", 0L)
        runCurrent()
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..2), emptyList())
        runCurrent()
        assertTrue(connection.thumbnailRequests.isEmpty(), "no thumbnail competes with the running download")
        connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertEquals(listOf(0, 1, 2).map(::thumbHandle), connection.thumbnailRequests)
        controller.closeAndJoin()
    }

    @Test
    fun reopeningADayStopsTheOldLoaderAndDropsItsDemand() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        val oldRevision = registry.revision()
        controller.requestThumbnails("camera", oldRevision, photoIds(0..1), emptyList())
        runCurrent()
        assertEquals(2, connection.thumbnailRequests.size)
        // Re-opening the day (same day, same generation) still publishes a new revision.
        controller.browseDate("camera", UNKNOWN_DATE_KEY, expectedRevision = oldRevision)
        runCurrent()
        assertTrue(registry.revision() > oldRevision)
        controller.requestThumbnails("camera", oldRevision, photoIds(2..5), emptyList())
        runCurrent()
        assertEquals(2, connection.thumbnailRequests.size, "the old revision's demand is dead")
        // No page boundary inside a day: a capture past the old 60-capture page is served directly.
        controller.requestThumbnails("camera", registry.revision(), photoIds(pageSize..pageSize), emptyList())
        runCurrent()
        assertEquals(thumbHandle(pageSize), connection.thumbnailRequests.last())
        // A day change issued from an earlier view (A -> B -> A) is refused instead of replacing this one.
        val before = connection.dayRequests.size
        controller.browseDate("camera", UNKNOWN_DATE_KEY, expectedRevision = oldRevision)
        runCurrent()
        assertEquals(before, connection.dayRequests.size)
        // Going back to the day list ends the loader; late layouts of the grid cause no traffic.
        val requests = connection.thumbnailRequests.size
        controller.showDates("camera")
        controller.requestThumbnails("camera", registry.revision() - 1, photoIds(pageSize..pageSize + 1), emptyList())
        runCurrent()
        assertEquals(requests, connection.thumbnailRequests.size)
        controller.closeAndJoin()
    }

    @Test
    fun aDayOpenedForTheViewerNamesTheCaptureItShowsFirst() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        controller.browseDate("camera", UNKNOWN_DATE_KEY, preferredPhotoIndex = pageSize + 1)
        runCurrent()
        assertEquals(listOf(thumbHandle(pageSize + 1)), connection.thumbnailRequests)
        controller.closeAndJoin()
    }

    // ---- Date navigation through the ViewModel ----

    @Test
    fun backConfirmsClearingSelectionBeforeReturningToDates() = runTest {
        val connection = datedConnection()
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller).apply { browseOnly = true }
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(model.visit, "127.0.0.1"))
        runCurrent()
        model.maybeAutoEnterBrowser()
        runCurrent()
        var browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(browser.open && browser.dateKey == null, "browse-only opens the day list, not a page")
        model.openDate("2024-05-01")
        runCurrent()
        model.togglePhotoSelection("a")
        assertEquals(setOf("a"), model.selectedPhotoIds)
        var exited = false
        model.navigateBack { exited = true }
        assertTrue(model.confirmClearSelectionBack)
        assertEquals("2024-05-01", registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        model.cancelClearSelectionBack()
        assertEquals(setOf("a"), model.selectedPhotoIds)
        model.navigateBack { exited = true }
        model.confirmClearSelectionAndBack()
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        assertTrue(model.selectedPhotoIds.isEmpty())
        assertFalse(exited)
        assertEquals(1, connection.catalogOpens)
        model.openDate("2024-05-02")
        runCurrent()
        model.navigateBack { exited = true }
        assertFalse(model.confirmClearSelectionBack)
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        model.navigateBack { exited = true }
        runCurrent()
        assertTrue(exited)
        controller.closeAndJoin()
    }

    @Test
    fun backWhileBusyIsExplainedInsteadOfIgnored() = runTest {
        val connection = datedConnection()
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller).apply { browseOnly = true }
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(model.visit, "127.0.0.1"))
        runCurrent()
        model.maybeAutoEnterBrowser()
        runCurrent()
        model.openDate("2024-05-01")
        runCurrent()
        controller.downloadPhoto("camera", 1L) // stays busy: the download is never completed
        runCurrent()
        var exited = false
        model.navigateBack { exited = true }
        assertTrue(model.backBlockedNotice)
        assertEquals("2024-05-01", registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        assertFalse(exited)
        model.dismissBackBlockedNotice()
        controller.cancelPhotoOperation("camera")
        runCurrent()
        controller.closeAndJoin()
    }

    @Test
    fun theViewerWalksTheWholeDayWithoutReloadingAndKeepsTheBatchSummary() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        model.openDate(UNKNOWN_DATE_KEY)
        runCurrent()
        model.recordBatchSummary(WifiBatchSummary(downloaded = 1, skipped = emptyMap()))
        model.openPhoto("photo:${pageSize - 1}")
        runCurrent()
        model.viewPhotoAt(pageSize) // past the old page boundary: still the same, already loaded day
        runCurrent()
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals(listOf(UNKNOWN_DATE_KEY), connection.dayRequests, "the day is loaded once")
        assertEquals(pageSize, model.viewedPhotoIndex)
        assertEquals("photo:$pageSize", model.viewedCapture()?.id)
        val last = groupCameraPhotos(browser.photos).size - 1
        model.viewPhotoAt(last + 1) // past the end of the day: the viewer stops
        runCurrent()
        assertEquals(pageSize, model.viewedPhotoIndex)
        assertEquals(1, connection.catalogOpens)
        assertTrue(model.batchSummary != null, "moving inside a day does not drop the batch summary")
        controller.closeAndJoin()
    }

    // ---- Drag range selection through the ViewModel ----

    private suspend fun kotlinx.coroutines.test.TestScope.rangeModel(
        connection: Connection = pagedConnection()
    ): Triple<WifiRemoteViewModel, WifiRemoteController, CameraSessionRegistry> {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        model.openDate(UNKNOWN_DATE_KEY)
        runCurrent()
        return Triple(model, controller, registry)
    }

    @Test
    fun dragSetsTheClosedRangeAgainstTheSelectionBeforeTheGestureAndShrinkingRestoresIt() = runTest {
        val (model, controller, _) = rangeModel()
        model.togglePhotoSelection("photo:9")
        val session = model.beginRangeSelection("photo:2")!!
        assertEquals(setOf("photo:9", "photo:2"), model.selectedPhotoIds, "the anchor is applied at once")
        assertTrue(model.updateRangeSelection(session, 5))
        assertEquals(setOf("photo:9") + photoIds(2..5), model.selectedPhotoIds)
        assertTrue(model.updateRangeSelection(session, 0), "dragging past the anchor spans [0, 2]")
        assertEquals(setOf("photo:9") + photoIds(0..2), model.selectedPhotoIds)
        assertTrue(model.updateRangeSelection(session, 2))
        assertEquals(setOf("photo:9", "photo:2"), model.selectedPhotoIds, "shrinking back restores passed tiles")
        controller.closeAndJoin()
    }

    @Test
    fun anAlreadySelectedAnchorMakesTheWholeDragADeselection() = runTest {
        val (model, controller, _) = rangeModel()
        photoIds(0..6).forEach { model.togglePhotoSelection(it) }
        val session = model.beginRangeSelection("photo:3")!!
        assertFalse(session.select)
        assertEquals(photoIds(0..6).toSet() - "photo:3", model.selectedPhotoIds)
        model.updateRangeSelection(session, 5)
        assertEquals(setOf("photo:0", "photo:1", "photo:2", "photo:6"), model.selectedPhotoIds)
        controller.closeAndJoin()
    }

    @Test
    fun aGestureFromAnEarlierDayViewNeverWritesIntoTheSelection() = runTest {
        val (model, controller, registry) = rangeModel()
        val session = model.beginRangeSelection("photo:1")!!
        // The same day opened again (day list -> day): the revision changed.
        controller.showDates("camera")
        model.openDate(UNKNOWN_DATE_KEY)
        runCurrent()
        assertFalse(model.updateRangeSelection(session, 3), "A -> B -> A does not revive the old gesture")
        assertEquals(setOf("photo:1"), model.selectedPhotoIds)
        // A refresh (new generation) is rejected as well.
        val fresh = model.beginRangeSelection("photo:2")!!
        controller.browseDates("camera")
        runCurrent()
        assertFalse(model.updateRangeSelection(fresh, 4))
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey == null)
        controller.closeAndJoin()
    }

    @Test
    fun rangeSelectionIsRefusedWhileBusyOrViewingAndAnAnchorMustBeOnThePage() = runTest {
        val (model, controller, _) = rangeModel()
        assertNull(model.beginRangeSelection("photo:999"), "anchor not on this day")
        val late = assertNotNull(
            model.beginRangeSelection("photo:${pageSize + 1}"), "the whole day is one range: no page boundary"
        )
        assertTrue(model.updateRangeSelection(late, 2), "a range may span the old page boundary")
        assertEquals(photoIds(2..pageSize + 1).toSet(), model.selectedPhotoIds)
        model.clearPhotoSelection()
        val session = model.beginRangeSelection("photo:1")!!
        model.previewPhoto("photo:2") // the magnifier opens the viewer even while selecting
        runCurrent()
        assertTrue(model.viewedPhotoIndex != null)
        assertFalse(model.updateRangeSelection(session, 3), "the viewer ends the gesture")
        assertNull(model.beginRangeSelection("photo:4"))
        model.closePhoto()
        controller.downloadPhoto("camera", 0L) // never completed: busy
        runCurrent()
        assertFalse(model.updateRangeSelection(session, 3), "a running transfer ends the gesture")
        assertNull(model.beginRangeSelection("photo:4"))
        controller.cancelPhotoOperation("camera")
        runCurrent()
        controller.closeAndJoin()
    }

    @Test
    fun aSecondGestureBegunRetiresTheFirst() = runTest {
        val (model, controller, _) = rangeModel()
        val first = model.beginRangeSelection("photo:1")!!
        val second = model.beginRangeSelection("photo:8")!!

        assertFalse(
            model.updateRangeSelection(first, 4),
            "an update of gesture A after gesture B began must be dropped",
        )
        assertTrue(model.updateRangeSelection(second, 9))
        assertEquals(photoIds(8..9).toSet(), model.selectedPhotoIds)
        controller.closeAndJoin()
    }

    @Test
    fun aManualSelectionChangeMidDragRetiresTheOldGesture() = runTest {
        val (model, controller, _) = rangeModel()
        val session = model.beginRangeSelection("photo:2")!!
        assertEquals(setOf("photo:2"), model.selectedPhotoIds)

        model.clearPhotoSelection()
        assertTrue(model.selectedPhotoIds.isEmpty(), "the manual clear is applied at once")
        assertFalse(
            model.updateRangeSelection(session, 5),
            "the old gesture must not rebuild the selection from its stale initial",
        )
        assertTrue(model.selectedPhotoIds.isEmpty())

        val second = model.beginRangeSelection("photo:6")!!
        model.togglePhotoSelection("photo:0")
        assertFalse(model.updateRangeSelection(second, 8), "a tap toggle retires the gesture too")
        assertEquals(setOf("photo:6", "photo:0"), model.selectedPhotoIds)
        controller.closeAndJoin()
    }

    @Test
    fun endingTheGestureRetiresItsSessionForGood() = runTest {
        val (model, controller, _) = rangeModel()
        val session = model.beginRangeSelection("photo:2")!!

        model.endRangeSelection()

        assertFalse(model.updateRangeSelection(session, 5), "an ended gesture never writes again")
        assertEquals(setOf("photo:2"), model.selectedPhotoIds)
        val fresh = model.beginRangeSelection("photo:3")!!
        assertTrue(model.updateRangeSelection(fresh, 4), "a later gesture works normally")
        controller.closeAndJoin()
    }

    // ---- Unified download planner through the ViewModel ----

    @Test
    fun jpegOnlyBatchOfOnlyHeifIsASettledNoOpSummaryAndNeverStartsADownload() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.recordBatchSummary(WifiBatchSummary(5, emptyMap())) // an older summary must not survive
        model.togglePhotoSelection("h")
        val started = mutableListOf<List<WifiPhotoDownload>>()

        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, registry.get("camera")!!.wifiRemote) { started += it }

        assertTrue(started.isEmpty(), "no empty download is submitted, no transcode fallback")
        assertEquals(WifiBatchSummary(0, mapOf(WifiSkipReason.NoJpeg to 1)), model.batchSummary)
        assertTrue(model.batchSummarySettled(), "a local no-op result is settled on its own")
        assertTrue(model.selectedPhotoIds.isEmpty(), "a skipped-only batch exits selection mode")
        assertEquals(WifiImageTransferStatus.Idle, registry.get("camera")!!.wifiRemote.imageTransfer.status)
        controller.closeAndJoin()
    }

    @Test
    fun aNoOpBatchAfterAFailedTransferClearsTheStaleTerminalAndShowsItsOwnSummary() = runTest {
        val registry = CameraSessionRegistry()
        val connection = plannerConnection()
        val downloadResults = Channel<WifiImageTransferState>(Channel.UNLIMITED)
        connection.downloadResults = downloadResults
        // A previous transfer ended Failed with its reason; the terminal line is still up.
        downloadResults.trySend(
            WifiImageTransferState(
                WifiImageTransferStatus.Failed,
                failureReason = WifiTransferFailureReason.Timeout
            )
        )
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos("camera", listOf(originalFile(2)))
        runCurrent()
        assertEquals(WifiImageTransferStatus.Failed, registry.get("camera")!!.wifiRemote.imageTransfer.status)

        model.togglePhotoSelection("h")
        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, registry.get("camera")!!.wifiRemote) {}

        assertEquals(WifiBatchSummary(0, mapOf(WifiSkipReason.NoJpeg to 1)), model.batchSummary)
        assertTrue(model.batchSummarySettled(), "the no-op result settles locally")
        val transfer = registry.get("camera")!!.wifiRemote.imageTransfer
        assertEquals(WifiImageTransferStatus.Idle, transfer.status, "the stale Failed terminal is cleared")
        assertTrue(
            shouldShowBatchSummary(model.batchSummarySettled(), transfer),
            "the fresh downloaded-0/skipped-N summary is no longer masked",
        )
        controller.closeAndJoin()
    }

    @Test
    fun originalBatchWithNothingLeftIsALocalSummaryAndStartsNothing() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("big")
        var started = 0

        model.requestBatchDownload(WifiFormatPolicy.Original, registry.get("camera")!!.wifiRemote) { started++ }

        assertEquals(0, started)
        assertEquals(WifiBatchSummary(0, mapOf(WifiSkipReason.TooLarge to 1)), model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun originalBatchPlanAndSingleCaptureDownloadBothTakeEveryOriginalFileInOneRequest() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("jr")
        val state = registry.get("camera")!!.wifiRemote
        assertEquals(listOf(originalFile(2), originalFile(3)), model.batchPlan(WifiFormatPolicy.Original, state).downloads)
        assertEquals(listOf(originalFile(2)), model.batchPlan(WifiFormatPolicy.JpegOnly, state).downloads)

        val started = mutableListOf<List<WifiPhotoDownload>>()
        model.recordBatchSummary(WifiBatchSummary(1, emptyMap()))
        model.downloadSingleCapture(listOf(originalFile(2), originalFile(3))) { started += it }
        assertEquals(listOf(listOf(originalFile(2), originalFile(3))), started, "JPG+RAW at once, no format picker")
        assertNull(model.batchSummary, "a single download drops an older batch summary")
        model.downloadSingleCapture(emptyList()) { started += it }
        assertEquals(1, started.size, "an empty plan never submits")
        controller.closeAndJoin()
    }

    @Test
    fun rawOnlyBatchFetchesOnlyRawsAndCountsPhotosWithoutRawAsSkipped() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        model.togglePhotoSelection("jr")
        val started = mutableListOf<List<WifiPhotoDownload>>()

        model.requestBatchDownload(WifiFormatPolicy.RawOnly, registry.get("camera")!!.wifiRemote) { started += it }

        assertEquals(listOf(listOf(originalFile(3))), started, "only the RAW, the HEIF-only photo is not replaced")
        assertEquals(WifiBatchSummary(1, mapOf(WifiSkipReason.NoRaw to 1)), model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun rawOnlyBatchWithoutAnyRawIsASettledNoOpSummary() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        var started = 0

        model.requestBatchDownload(WifiFormatPolicy.RawOnly, registry.get("camera")!!.wifiRemote) { started++ }

        assertEquals(0, started)
        assertEquals(WifiBatchSummary(0, mapOf(WifiSkipReason.NoRaw to 1)), model.batchSummary)
        assertTrue(model.batchSummarySettled())
        controller.closeAndJoin()
    }

    @Test
    fun askBatchChoicesPlanEachFormatOverTheSelectionAndThePickRunsLikeAFixedSetting() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        model.togglePhotoSelection("jr")
        val state = registry.get("camera")!!.wifiRemote

        val choices = model.batchChoices(state)
        assertEquals(listOf(WifiFormatPolicy.JpegOnly, WifiFormatPolicy.RawOnly, WifiFormatPolicy.Original), choices.map { it.policy })
        assertEquals(listOf(originalFile(2)), choices[0].plan.downloads)
        assertEquals(mapOf(WifiSkipReason.NoJpeg to 1), choices[0].plan.skipped, "the HEIF-only photo is skipped under JPG")
        assertEquals(listOf(originalFile(3)), choices[1].plan.downloads)
        assertEquals(mapOf(WifiSkipReason.NoRaw to 1), choices[1].plan.skipped)
        assertEquals(listOf(originalFile(1), originalFile(2), originalFile(3)), choices[2].plan.downloads)
        for (choice in choices) assertEquals(model.batchPlan(choice.policy, state), choice.plan)

        // Confirming a choice is the fixed-setting batch request with that policy.
        val started = mutableListOf<List<WifiPhotoDownload>>()
        model.requestBatchDownload(choices[1].policy, state) { started += it }
        assertEquals(listOf(listOf(originalFile(3))), started)
        assertEquals(WifiBatchSummary(1, mapOf(WifiSkipReason.NoRaw to 1)), model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun pruneHiddenSelectionDropsFullySavedAndPreservesBatchSummary() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        model.togglePhotoSelection("jr")
        val summary = WifiBatchSummary(1, emptyMap())
        model.recordBatchSummary(summary)

        model.pruneHiddenSelection(onlyUnsaved = true, saved = setOf(originalFile(1)))
        assertEquals(setOf("jr"), model.selectedPhotoIds)
        assertEquals(summary, model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun retryableBatchDownloadsAreScopedToCurrentSessionAndCatalogGeneration() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller, testScheduler.timeSource, backgroundScope)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        model.togglePhotoSelection("jr")
        val state = registry.get("camera")!!.wifiRemote

        val started = mutableListOf<List<WifiPhotoDownload>>()
        model.requestBatchDownload(WifiFormatPolicy.Original, state) { started += it }
        assertEquals(listOf(listOf(originalFile(1), originalFile(2), originalFile(3))), started)

        // Simulate handle 1 already saved while 2 and 3 failed.
        val partialSavedState = state.copy(
            photoBrowser = state.photoBrowser.copy(savedDownloads = setOf(originalFile(1))),
            imageTransfer = WifiImageTransferState(WifiImageTransferStatus.Failed),
        )
        registry.updateWifiRemote("camera", partialSavedState)
        assertEquals(
            listOf(originalFile(2), originalFile(3)),
            model.retryableBatchDownloads(partialSavedState),
        )

        val retried = mutableListOf<List<WifiPhotoDownload>>()
        model.retryFailedBatchDownloads(partialSavedState) { retried += it }
        assertEquals(listOf(listOf(originalFile(2), originalFile(3))), retried)

        // Catalog generation change or disconnect clears retryable handles and blocks stale callbacks.
        val newGenerationState = partialSavedState.copy(
            photoBrowser = partialSavedState.photoBrowser.copy(browserGeneration = state.photoBrowser.browserGeneration + 1),
        )
        registry.updateWifiRemote("camera", newGenerationState)
        assertTrue(model.retryableBatchDownloads(newGenerationState).isEmpty())
        val staleRetried = mutableListOf<List<WifiPhotoDownload>>()
        model.retryFailedBatchDownloads(partialSavedState) { staleRetried += it }
        assertTrue(staleRetried.isEmpty())

        model.disconnectAndExit {}
        runCurrent()
        assertTrue(model.retryableBatchDownloads(partialSavedState).isEmpty())
        controller.closeAndJoin()
    }

    // ---- Date list cover thumbnails (#17) ----

    @Test
    fun dateListCoverThumbnailsDoNotBatchAtRest() = runTest {
        val connection = twoDayConnection().apply { thumbnailImage = PreviewBitmap(160, 120) }
        val controller = WifiRemoteController(backgroundScope, CameraSessionRegistry(), { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        assertTrue(connection.thumbnailRequests.isEmpty(), "No cover request until visible rows are reported")
        assertTrue(controller.dateCoverThumbnails.value.isEmpty())
        controller.requestDateCovers(
            "camera",
            controller.sessions.value["CAMERA"]!!.wifiRemote.photoBrowser.browserGeneration,
            emptyList(),
        )
        runCurrent()
        assertTrue(connection.thumbnailRequests.isEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun dateListCoverThumbnailsLoadLazilyForVisibleRowsAtMostOncePerDay() = runTest {
        val connection = twoDayConnection().apply { thumbnailImage = PreviewBitmap(160, 120) }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        val cover1 = browser.dates[0].coverHandle!!
        val cover2 = browser.dates[1].coverHandle!!
        // Only the first visible row is reported -> only its cover is requested.
        controller.requestDateCovers("camera", browser.browserGeneration, listOf(cover1))
        runCurrent()
        assertEquals(listOf(cover1), connection.thumbnailRequests)
        assertEquals(setOf(cover1), controller.dateCoverThumbnails.value.keys)
        // Reporting the same row again or returning from a day must not re-request cover1.
        controller.requestDateCovers("camera", browser.browserGeneration, listOf(cover1))
        runCurrent()
        assertEquals(listOf(cover1), connection.thumbnailRequests)
        controller.browseDate("camera", browser.dates[0].key)
        runCurrent()
        controller.showDates("camera")
        runCurrent()
        val genAfterReturn = registry.get("camera")!!.wifiRemote.photoBrowser.browserGeneration
        controller.requestDateCovers("camera", genAfterReturn, listOf(cover1, cover2))
        runCurrent()
        assertEquals(listOf(cover1, cover2), connection.thumbnailRequests)
        assertEquals(setOf(cover1, cover2), controller.dateCoverThumbnails.value.keys)
        controller.closeAndJoin()
    }

    @Test
    fun coveredDaysCanBeRefetchedAfterEvictionAndFailuresStaySettled() = runTest {
        val connection = Connection().apply {
            photos = (1L..25L).map { handle ->
                val date = "202611${handle.toString().padStart(2, '0')}T100000"
                WifiCameraPhoto(handle, "$handle.JPG", 100, "image/jpeg", date, captureId = "p:$handle")
            }
            thumbnailHook = { if (it == 2L) error("Unavailable") }
        }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        connection.thumbnailImage = PreviewBitmap(640, 640)
        try {
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            controller.browseDates("camera")
            runCurrent()
            val generation = registry.get("camera")!!.wifiRemote.photoBrowser.browserGeneration
            for (handle in 1L..25L) {
                controller.requestDateCovers("camera", generation, listOf(handle))
                runCurrent()
            }
            val maxItems = (THUMBNAIL_CACHE_BYTES / (640 * 640 * 4)).toInt()
            assertEquals(maxItems, controller.dateCoverThumbnails.value.size)
            assertFalse(1L in controller.dateCoverThumbnails.value)
            val dateKey = registry.get("camera")!!.wifiRemote.photoBrowser.dates.first { it.coverHandle == 1L }.key
            controller.browseDate("camera", dateKey, preferredPhotoIndex = 0)
            runCurrent()
            assertEquals(setOf(1L), controller.thumbnails.value.keys)
            assertEquals(maxItems - 1, controller.dateCoverThumbnails.value.size, "grid spent the shared budget")
            controller.showDates("camera")
            runCurrent()
            controller.requestDateCovers("camera", generation, listOf(1L, 2L))
            runCurrent()
            assertEquals(3, connection.thumbnailRequests.count { it == 1L }, "initial cover, tile, and refetched cover")
            assertEquals(1, connection.thumbnailRequests.count { it == 2L }, "failed cover was skipped")
        } finally {
            controller.closeAndJoin()
        }
    }

    @Test
    fun dateListCoverThumbnailsCancelImmediatelyOnRefreshAndDisconnect() = runTest {
        val connection = twoDayConnection().apply { thumbnailImage = PreviewBitmap(160, 120) }
        val stall = CompletableDeferred<Unit>()
        connection.thumbnailHook = { stall.await() }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        val cover1 = browser.dates[0].coverHandle!!
        val cover2 = browser.dates[1].coverHandle!!
        controller.requestDateCovers("camera", browser.browserGeneration, listOf(cover1, cover2))
        runCurrent()
        assertEquals(listOf(cover1), connection.thumbnailRequests)
        // Refreshing cancels the in-flight cover1 and never starts cover2.
        controller.browseDates("camera")
        runCurrent()
        assertEquals(listOf(cover1), connection.thumbnailRequests)
        assertTrue(controller.dateCoverThumbnails.value.isEmpty())
        // Re-requesting on the new generation and disconnecting cancels immediately too.
        val gen2 = registry.get("camera")!!.wifiRemote.photoBrowser.browserGeneration
        controller.requestDateCovers("camera", gen2, listOf(cover1, cover2))
        runCurrent()
        assertEquals(listOf(cover1, cover1), connection.thumbnailRequests)
        controller.closeAndJoin()
        assertEquals(listOf(cover1, cover1), connection.thumbnailRequests)
        assertTrue(controller.dateCoverThumbnails.value.isEmpty())
    }

    @Test
    fun dateListCoverThumbnailsDropStaleGenerationBeforeWriteBack() = runTest {
        val lateBitmap = PreviewBitmap(160, 120)
        val stall = CompletableDeferred<Unit>()
        val connection = object : WifiRemoteConnection {
            override val cameraName = "Test camera"
            override val canCapture = false
            override val canTransferImages = true
            override val hasLiveViewStream = false
            private val photos = listOf(
                WifiCameraPhoto(10L, "A.JPG", 100, "image/jpeg", "20240502T100000", captureId = "a"),
                WifiCameraPhoto(20L, "B.JPG", 100, "image/jpeg", "20240501T100000", captureId = "b"),
            )
            private val snapshot = CatalogSnapshot.of(groupCameraPhotos(photos))
            override suspend fun openCatalog() = snapshot.dates
            override suspend fun dayPhotos(dateKey: String) = snapshot.day(dateKey)
            override suspend fun photoThumbnail(handle: Long, stats: ThumbnailStatsSink?): ImageBitmap? {
                // Non-cooperative: ignores cancellation and returns an old bitmap after refresh.
                withContext(NonCancellable) { stall.await() }
                return lateBitmap
            }
            override val images: Flow<ImageBitmap> = emptyFlow()
            override val lost: Flow<Unit> = flow { awaitCancellation() }
            override suspend fun capture() = error("unused")
            override suspend fun close() {}
        }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        val gen1 = registry.get("camera")!!.wifiRemote.photoBrowser.browserGeneration
        controller.requestDateCovers("camera", gen1, listOf(10L))
        runCurrent()
        // Refresh bumps generation while the old photoThumbnail is in-flight.
        controller.browseDates("camera")
        runCurrent()
        stall.complete(Unit)
        runCurrent()
        assertTrue(
            controller.dateCoverThumbnails.value.isEmpty(),
            "A stale generation response must never be written into dateCoverThumbnails",
        )
        controller.closeAndJoin()
    }

    /**
     * Records every state the registry publishes. Launched on the plain test dispatcher this collector would run only
     * once the controller yields, back-to-back updates collapse to the last one, and a "never emitted" assertion
     * would see a sample instead of the sequence.
     */
    private fun TestScope.recordWifiRemoteStates(
        registry: CameraSessionRegistry,
        history: MutableList<WifiRemoteState>,
    ) = launch(start = CoroutineStart.UNDISPATCHED, context = UnconfinedTestDispatcher(testScheduler)) {
        registry.sessions.collect { it["CAMERA"]?.wifiRemote?.let(history::add) }
    }

    private fun transferConnection(
        photos: List<WifiCameraPhoto>,
        store: CameraImageStore,
        scope: kotlinx.coroutines.CoroutineScope,
    ): Pair<WifiRemoteConnection, PtpIpCommandQueue> {
        fun number(value: Long, size: Int) = ByteArray(size) { (value ushr (8 * it)).toByte() }
        fun ptpString(value: String) = byteArrayOf((value.length + 1).toByte()) +
            value.fold(byteArrayOf()) { bytes, char -> bytes + number(char.code.toLong(), 2) } + byteArrayOf(0, 0)
        fun objectInfo(photo: WifiCameraPhoto): ByteArray {
            val formatCode = when (photo.mimeType) {
                "image/heif" -> 0xb110L
                "image/x-sony-arw" -> 0xb101L
                else -> 0x3801L
            }
            return number(1, 4) + number(formatCode, 2) + number(0, 2) + number(photo.size, 4) +
                ByteArray(40) + ptpString(photo.filename) + ptpString(photo.capturedAt) + byteArrayOf(0, 0)
        }
        val byHandle = photos.associateBy { it.handle }
        val ready = SonyPtpInitializationResult.Ready(
            "4.00", 310,
            SonyExtendedDeviceInfo(300, setOf(0xd295), emptySet()),
            PtpDeviceInfo(setOf(0x1004, 0x1007, 0x1008, 0x9211, 0x9212, 0x9209)), null,
        )
        val transport = object : PtpIpCommandTransport {
            val replies = Channel<PtpIpPacket>(Channel.UNLIMITED)
            override suspend fun receive() = replies.receive()
            override suspend fun send(packet: PtpIpPacket) {
                if (packet.type != 6) return
                fun read(offset: Int, size: Int) = (0 until size).fold(0L) { n, i ->
                    n or ((packet.body[offset + i].toLong() and 255) shl (8 * i))
                }
                val id = read(6, 4).toInt()
                val code = read(4, 2).toInt()
                val params = (10 until packet.body.size step 4).map { read(it, 4) }
                val data = when (code) {
                    0x9209 -> number(1, 8) + number(0xd295, 2) + number(4, 2) + byteArrayOf(0, 1) +
                        number(0, 2) + number(1, 2) + byteArrayOf(0)
                    0x1004 -> number(1, 4) + number(0x10001, 4)
                    0x1007 -> number(photos.size.toLong(), 4) +
                        photos.fold(byteArrayOf()) { bytes, photo -> bytes + number(photo.handle, 4) }
                    0x1008 -> objectInfo(byHandle.getValue(params.first()))
                    0x9211 -> ByteArray(params.last().toInt()) { ((params[1] + it) % 251).toByte() }
                    else -> null
                }
                if (data != null) {
                    replies.send(PtpIpOperations.startData(id, data.size))
                    replies.send(PtpIpOperations.endData(id, data))
                }
                replies.send(PtpIpPacket(7, number(0x2001, 2) + number(id.toLong(), 4)))
            }
        }
        val queue = PtpIpCommandQueue(transport, scope)
        val transfer = SonyImageTransfer(queue, ready, store = store)
        val connection = object : WifiRemoteConnection {
            override val cameraName = "Transfer camera"
            override val canCapture = false
            override val canTransferImages = true
            override val canConvertHeif = store.canConvertHeif
            override val images: Flow<ImageBitmap> = emptyFlow()
            override val lost: Flow<Unit> = flow { awaitCancellation() }
            override suspend fun capture() = WifiCaptureStatus.Rejected
            override suspend fun openCatalog() = transfer.openCatalog()
            override suspend fun dayPhotos(dateKey: String) = transfer.dayPhotos(dateKey)
            override suspend fun downloadPhoto(
                handle: Long,
                format: WifiPhotoDownloadFormat,
                onProgress: (WifiImageTransferState) -> Unit,
            ) = transfer.download(handle, format, onProgress)
            override suspend fun closePhotoBrowser() = transfer.closeBrowser()
            override suspend fun close() = queue.close()
        }
        return connection to queue
    }

    @Test
    fun cancellingDownloadWhenConnectionThrowsExceptionOrReturnsFailurePublishesOnlyCancelled() = runTest {
        for (race in listOf("throw-non-cancel", "throw-timeout", "return-storage-failure", "return-conversion-failure")) {
            val timeout = if (race == "throw-timeout") timeoutException() else null
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val photos = listOf(
                WifiCameraPhoto(1L, "DSC.HIF", 100L, "image/heif", "20240501T100000", captureId = "c1")
            )
            val snapshot = CatalogSnapshot.of(groupCameraPhotos(photos))
            val connection = object : WifiRemoteConnection {
                override val cameraName = "Race camera"
                override val canCapture = false
                override val canTransferImages = true
                override val canConvertHeif = true
                override val images: Flow<ImageBitmap> = emptyFlow()
                override val lost: Flow<Unit> = flow { awaitCancellation() }
                override suspend fun capture() = WifiCaptureStatus.Rejected
                override suspend fun openCatalog() = snapshot.dates
                override suspend fun dayPhotos(dateKey: String) = snapshot.day(dateKey)
                override suspend fun downloadPhoto(
                    handle: Long,
                    format: WifiPhotoDownloadFormat,
                    onProgress: (WifiImageTransferState) -> Unit,
                ): WifiImageTransferState {
                    onProgress(WifiImageTransferState(WifiImageTransferStatus.Downloading, "DSC.HIF", 20, 100))
                    return withContext(NonCancellable) {
                        entered.complete(Unit)
                        release.await()
                        // A late progress callback emitted after cancel must not publish Converting.
                        onProgress(WifiImageTransferState(WifiImageTransferStatus.Converting, "DSC.jpg"))
                        when (race) {
                            "throw-non-cancel" -> throw IllegalStateException("I/O error overlapping cancel")
                            "throw-timeout" -> throw checkNotNull(timeout)
                            "return-storage-failure" -> WifiImageTransferState(
                                WifiImageTransferStatus.Failed,
                                "DSC.HIF",
                                failureReason = WifiTransferFailureReason.Storage,
                            )
                            else -> WifiImageTransferState(
                                WifiImageTransferStatus.ConversionFailed,
                                "DSC.jpg",
                            )
                        }
                    }
                }
                override suspend fun close() {}
            }
            val registry = CameraSessionRegistry()
            val history = mutableListOf<WifiRemoteState>()
            val recorder = recordWifiRemoteStates(registry, history)
            val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            openFirstDay(controller)
            history.clear()

            val format = if (race == "return-conversion-failure") {
                WifiPhotoDownloadFormat.Jpeg
            } else {
                WifiPhotoDownloadFormat.Original
            }
            controller.downloadPhoto("camera", 1L, format)
            entered.await()
            controller.cancelPhotoOperation("camera")
            runCurrent()
            release.complete(Unit)
            runCurrent()

            val finalState = registry.get("camera")!!.wifiRemote
            assertEquals(WifiImageTransferStatus.Cancelled, finalState.imageTransfer.status, "race=$race")
            assertFalse(finalState.photoBrowser.failed, "race=$race must not mark browser failed")
            assertTrue(finalState.photoBrowser.savedDownloads.isEmpty(), "race=$race")
            assertTrue(
                history.none {
                    it.imageTransfer.status == WifiImageTransferStatus.Converting ||
                        it.imageTransfer.status == WifiImageTransferStatus.Failed ||
                        it.imageTransfer.status == WifiImageTransferStatus.ConversionFailed ||
                        it.photoBrowser.failed
                },
                "race=$race must never emit late progress or error state: ${history.map { it.imageTransfer.status to it.photoBrowser.failed }}",
            )
            recorder.cancel()
            controller.closeAndJoin()
        }
    }

    @Test
    fun cancellingWriteOrPrepareThroughRealTransferPublishesOnlyCancelledAndAbortsDestination() = runTest {
        for (stage in listOf("write", "prepare")) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var aborted = false
            var committed = false
            val destination = object : CameraImageDestination {
                override suspend fun write(bytes: ByteArray) {
                    if (stage == "write") {
                        withContext(NonCancellable) {
                            entered.complete(Unit)
                            release.await()
                            throw IllegalStateException("simulated write I/O error after cancel")
                        }
                    }
                }

                override suspend fun prepare() {
                    if (stage == "prepare") {
                        withContext(NonCancellable) {
                            entered.complete(Unit)
                            release.await()
                            throw IllegalStateException("simulated prepare I/O error after cancel")
                        }
                    }
                }

                override suspend fun commit() { committed = true }
                override suspend fun abort() { aborted = true }
            }
            val store = object : CameraImageStore {
                override val canConvertHeif = true
                override suspend fun create(info: SonyImageInfo) = destination
                override suspend fun createJpeg(info: SonyImageInfo) = destination
            }
            val photos = listOf(
                WifiCameraPhoto(1L, "DSC.HIF", 100L, "image/heif", "20240501T100000", captureId = "c1")
            )
            val (connection, queue) = transferConnection(photos, store, backgroundScope)
            val registry = CameraSessionRegistry()
            val history = mutableListOf<WifiRemoteState>()
            val recorder = recordWifiRemoteStates(registry, history)
            val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            openFirstDay(controller)
            history.clear()

            val format = if (stage == "prepare") WifiPhotoDownloadFormat.Jpeg else WifiPhotoDownloadFormat.Original
            controller.downloadPhoto("camera", 1L, format)
            entered.await()
            controller.cancelPhotoOperation("camera")
            runCurrent()
            release.complete(Unit)
            runCurrent()

            val finalState = registry.get("camera")!!.wifiRemote
            assertEquals(WifiImageTransferStatus.Cancelled, finalState.imageTransfer.status, "stage=$stage")
            assertFalse(finalState.photoBrowser.failed, "stage=$stage")
            assertTrue(finalState.photoBrowser.savedDownloads.isEmpty(), "stage=$stage")
            assertTrue(aborted, "stage=$stage must abort destination")
            assertFalse(committed, "stage=$stage must not commit destination")
            assertTrue(
                history.none {
                    it.imageTransfer.status == WifiImageTransferStatus.Failed ||
                        it.imageTransfer.status == WifiImageTransferStatus.ConversionFailed ||
                        it.photoBrowser.failed
                },
                "stage=$stage emitted error state: ${history.map { it.imageTransfer.status to it.photoBrowser.failed }}",
            )
            if (stage == "prepare") {
                assertTrue(
                    history.any { it.imageTransfer.status == WifiImageTransferStatus.Converting },
                    "prepare stage must have entered Converting before cancel",
                )
            }
            recorder.cancel()
            controller.closeAndJoin()
            queue.close()
        }
    }

    @Test
    fun pureStorageAndConversionFailuresKeepReasonAndRemainRetryableThroughController() = runTest {
        for (format in WifiPhotoDownloadFormat.entries) {
            val isJpeg = format == WifiPhotoDownloadFormat.Jpeg
            var attempt = 0
            val abortedFlags = mutableListOf<Boolean>()
            val committedFlags = mutableListOf<Boolean>()
            val store = object : CameraImageStore {
                override val canConvertHeif = true
                private fun makeDestination(): CameraImageDestination {
                    val index = attempt++
                    abortedFlags += false
                    committedFlags += false
                    return object : CameraImageDestination {
                        override suspend fun write(bytes: ByteArray) {
                            if (index == 0 && !isJpeg) throw IllegalStateException("pure write I/O error")
                        }

                        override suspend fun prepare() {
                            if (index == 0 && isJpeg) throw IllegalStateException("pure prepare I/O error")
                        }

                        override suspend fun commit() { committedFlags[index] = true }
                        override suspend fun abort() { abortedFlags[index] = true }
                    }
                }

                override suspend fun create(info: SonyImageInfo) = makeDestination()
                override suspend fun createJpeg(info: SonyImageInfo) = makeDestination()
            }
            val photos = listOf(
                WifiCameraPhoto(1L, "DSC.HIF", 100L, "image/heif", "20240501T100000", captureId = "c1")
            )
            val (connection, queue) = transferConnection(photos, store, backgroundScope)
            val registry = CameraSessionRegistry()
            val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            openFirstDay(controller)

            controller.downloadPhoto("camera", 1L, format)
            runCurrent()
            val failed = registry.get("camera")!!.wifiRemote
            assertEquals(
                if (isJpeg) WifiImageTransferStatus.ConversionFailed else WifiImageTransferStatus.Failed,
                failed.imageTransfer.status,
                "format=$format",
            )
            assertEquals(
                if (isJpeg) null else WifiTransferFailureReason.Storage,
                failed.imageTransfer.failureReason,
                "format=$format",
            )
            assertTrue(failed.photoBrowser.savedDownloads.isEmpty(), "format=$format")
            assertTrue(abortedFlags[0] && !committedFlags[0], "format=$format must abort failed destination")

            // Retry the exact same photo and format: must succeed cleanly.
            controller.downloadPhoto("camera", 1L, format)
            runCurrent()
            val retried = registry.get("camera")!!.wifiRemote
            assertEquals(WifiImageTransferStatus.Saved, retried.imageTransfer.status, "retry format=$format")
            assertEquals(
                setOf(WifiPhotoDownload(1L, format)),
                retried.photoBrowser.savedDownloads,
                "retry format=$format",
            )
            assertTrue(committedFlags[1] && !abortedFlags[1], "retry format=$format")
            controller.closeAndJoin()
            queue.close()
        }
    }

    @Test
    fun cancellationDuringCommitPreservesSavedResultForSingleAndBatchDownloads() = runTest {
        for (batch in listOf(false, true)) {
            val enteredCommit = CompletableDeferred<Unit>()
            val releaseCommit = CompletableDeferred<Unit>()
            val destinations = mutableListOf<Pair<BooleanArray, BooleanArray>>() // [committed], [aborted]
            val store = object : CameraImageStore {
                override suspend fun create(info: SonyImageInfo): CameraImageDestination {
                    val committed = booleanArrayOf(false)
                    val aborted = booleanArrayOf(false)
                    val isFirst = destinations.isEmpty()
                    destinations += committed to aborted
                    return object : CameraImageDestination {
                        override suspend fun write(bytes: ByteArray) {}
                        override suspend fun commit() {
                            if (isFirst) {
                                enteredCommit.complete(Unit)
                                releaseCommit.await()
                            }
                            committed[0] = true
                        }

                        override suspend fun abort() {
                            aborted[0] = true
                        }
                    }
                }
            }
            val photos = listOf(
                WifiCameraPhoto(1L, "ONE.JPG", 100L, "image/jpeg", "20240501T100000", captureId = "c1"),
                WifiCameraPhoto(2L, "TWO.JPG", 100L, "image/jpeg", "20240501T100001", captureId = "c2"),
            )
            val (connection, queue) = transferConnection(photos, store, backgroundScope)
            val registry = CameraSessionRegistry()
            val history = mutableListOf<WifiRemoteState>()
            val recorder = recordWifiRemoteStates(registry, history)
            val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            openFirstDay(controller)
            history.clear()

            if (batch) {
                controller.downloadPhotos("camera", listOf(originalFile(1L), originalFile(2L)))
            } else {
                controller.downloadPhoto("camera", 1L)
            }
            enteredCommit.await()
            controller.cancelPhotoOperation("camera")
            runCurrent()
            releaseCommit.complete(Unit)
            runCurrent()

            val finalState = registry.get("camera")!!.wifiRemote
            assertEquals(1, destinations.size, "batch=$batch must not start a second file after cancel during commit")
            assertTrue(destinations.single().first[0], "batch=$batch first file must remain committed")
            assertFalse(destinations.single().second[0], "batch=$batch first file must not be aborted")
            assertEquals(setOf(originalFile(1L)), finalState.photoBrowser.savedDownloads, "batch=$batch")
            assertEquals(1, finalState.imageTransfer.completedFiles, "batch=$batch")
            assertEquals(if (batch) 2 else 1, finalState.imageTransfer.totalFiles, "batch=$batch")
            assertEquals(
                if (batch) WifiImageTransferStatus.Cancelled else WifiImageTransferStatus.Saved,
                finalState.imageTransfer.status,
                "batch=$batch",
            )
            assertFalse(finalState.photoBrowser.failed, "batch=$batch")
            assertTrue(
                history.none {
                    it.imageTransfer.status == WifiImageTransferStatus.Failed ||
                        it.imageTransfer.status == WifiImageTransferStatus.ConversionFailed ||
                        it.photoBrowser.failed
                },
                "batch=$batch must never emit error states: ${history.map { it.imageTransfer.status }}",
            )
            if (!batch) {
                assertTrue(
                    history.none { it.imageTransfer.status == WifiImageTransferStatus.Cancelled },
                    "single photo committed before cancel must stay Saved without flipping to Cancelled",
                )
            } else {
                assertTrue(
                    history.none {
                        it.imageTransfer.status == WifiImageTransferStatus.Downloading &&
                            it.imageTransfer.completedFiles == 1
                    },
                    "batch cancelled during first commit must move straight to Cancelled without emitting Downloading(1/2)",
                )
            }
            recorder.cancel()
            controller.closeAndJoin()
            queue.close()
        }
    }

    @Test
    fun cancellationDuringTheCommitOfTheLastFileOfABatchKeepsTheSavedResult() = runTest {
        val enteredCommit = CompletableDeferred<Unit>()
        val releaseCommit = CompletableDeferred<Unit>()
        val destinations = mutableListOf<Pair<BooleanArray, BooleanArray>>() // [committed], [aborted]
        val store = object : CameraImageStore {
            override suspend fun create(info: SonyImageInfo): CameraImageDestination {
                val committed = booleanArrayOf(false)
                val aborted = booleanArrayOf(false)
                val isLast = destinations.size == 1
                destinations += committed to aborted
                return object : CameraImageDestination {
                    override suspend fun write(bytes: ByteArray) {}
                    override suspend fun commit() {
                        // The cancel has to land in the non-cancellable window of the last file's commit.
                        if (isLast) {
                            enteredCommit.complete(Unit)
                            releaseCommit.await()
                        }
                        committed[0] = true
                    }

                    override suspend fun abort() {
                        aborted[0] = true
                    }
                }
            }
        }
        val photos = listOf(
            WifiCameraPhoto(1L, "ONE.JPG", 100L, "image/jpeg", "20240501T100000", captureId = "c1"),
            WifiCameraPhoto(2L, "TWO.JPG", 100L, "image/jpeg", "20240501T100001", captureId = "c2"),
        )
        val (connection, queue) = transferConnection(photos, store, backgroundScope)
        val registry = CameraSessionRegistry()
        val history = mutableListOf<WifiRemoteState>()
        val recorder = recordWifiRemoteStates(registry, history)
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        history.clear()

        controller.downloadPhotos("camera", listOf(originalFile(1L), originalFile(2L)))
        enteredCommit.await()
        controller.cancelPhotoOperation("camera")
        runCurrent()
        releaseCommit.complete(Unit)
        runCurrent()

        val finalState = registry.get("camera")!!.wifiRemote
        assertEquals(2, destinations.size)
        assertTrue(destinations.all { it.first[0] }, "Both files must remain committed")
        assertTrue(destinations.none { it.second[0] }, "No file must be aborted")
        // Nothing is left to cancel once the last file is saved: the batch ends as saved, not as cancelled.
        assertEquals(WifiImageTransferStatus.Saved, finalState.imageTransfer.status)
        assertEquals(2, finalState.imageTransfer.completedFiles)
        assertEquals(2, finalState.imageTransfer.totalFiles)
        assertEquals(setOf(originalFile(1L), originalFile(2L)), finalState.photoBrowser.savedDownloads)
        assertFalse(finalState.photoBrowser.failed)
        assertTrue(
            history.none { it.imageTransfer.status == WifiImageTransferStatus.Cancelled },
            "A batch cancelled while its last file is being committed must never show Cancelled: " +
                history.map { "${it.imageTransfer.status}(${it.imageTransfer.completedFiles})" },
        )
        assertEquals(WifiImageTransferStatus.Saved, history.last().imageTransfer.status)
        assertEquals("CAMERA", controller.owner.value)
        recorder.cancel()
        controller.closeAndJoin()
        queue.close()
    }
}
