package com.saschl.cameragps.service.coordinator

import androidx.lifecycle.viewModelScope
import com.sasch.cameragps.sharednew.bluetooth.BleFailure
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.location.GeoLocation
import com.sasch.cameragps.sharednew.bluetooth.location.LocationSource
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.sasch.cameragps.sharednew.bluetooth.session.OrchestratorEvent
import com.sasch.cameragps.sharednew.bluetooth.session.PairingRetryPolicy
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionAcceptance
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionAction
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionOutcome
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionReceipt
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionRejection
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionTerminal
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailServiceActions
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailViewModel
import com.sasch.cameragps.sharednew.ui.device.PendingConnection
import com.saschl.cameragps.ui.device.FakeCameraDeviceDao
import com.saschl.cameragps.ui.device.deviceDetailDataSource
import com.saschl.cameragps.ui.pairing.PairingBondState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal enum class ReplayCamera { A, B }

internal enum class ReplayAction {
    Appear, Disappear, PauseRead, PauseServiceRead, ResumeRead, PauseInsert, ResumeInsert,
    ReplaceStart, Reassociate, Deny, Grant,
    Connect, Disconnect, Cancel, Photo, Abandon, Navigate, HoldConfig, Answer, Timeout, LateReply, Tick,
}

internal data class ReplayEvent(val action: ReplayAction, val camera: ReplayCamera) {
    override fun toString() = "${action.name}:${camera.name}"

    companion object {
        fun parse(input: String): List<ReplayEvent> =
            input.trim().split(Regex("\\s+")).filter(String::isNotEmpty).map { token ->
                val (action, camera) = token.split(':').also { require(it.size == 2) }
                ReplayEvent(ReplayAction.valueOf(action), ReplayCamera.valueOf(camera))
            }
    }
}

internal class ReplayViolation(val invariant: String, detail: String) : AssertionError("$invariant: $detail")

internal fun verifyReplay(condition: Boolean, invariant: String, detail: () -> String) {
    if (!condition) throw ReplayViolation(invariant, detail())
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class ConnectionReplayRig(private val test: TestScope) {
    private val job = Job(test.coroutineContext[Job])
    private val scope = CoroutineScope(test.coroutineContext + job)
    private val dao = FakeCameraDeviceDao()
    private val associations = ReplayCamera.entries.associate { it.name to it.ordinal + 1 }.toMutableMap()
    private val denied = mutableSetOf<String>()
    private val pausedReads = mutableMapOf<String, ReadPause>()
    private val staleIntentWrites = mutableListOf<String>()
    private val auditedDao = object : CameraDeviceDAO by dao {
        override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) {
            val writer = currentCoroutineContext()[IntentWriter]?.request
            if (writer?.address != deviceId || writer.associationId != associations[deviceId] ||
                enabled != (writer.source == DeviceConnectionSource.Connect)
            ) {
                staleIntentWrites += deviceId
            }
            dao.setDeviceEnabled(deviceId, enabled)
        }
    }
    private val transport = ReplayGattTransport(scope)
    private val requests = DeviceConnectionRequests(
        auditedDao, { associations.toMap() },
        { if (it in denied) PairingBondState.PermissionMissing else PairingBondState.Bonded },
        { true },
        linkEpoch = transport::linkEpoch,
        linkUp = transport::isConnected,
        isConnectionReady = { address ->
            transport.isConnected(address) && orchestrator.registry.get(address)?.isLocationReady == true
        },
        retireConnectingHandle = transport::retireConnecting,
    )
    private val location = ReplayLocation()
    private val summaries = mutableListOf<String>()
    private val orchestrator = CameraSessionOrchestrator(
        transport, location, dao, scope,
        pairingPolicy = PairingRetryPolicy(firstRetryDelayMs = 0),
        attemptNowMs = { test.currentTime },
        attemptSink = summaries::add,
    )
    private var handshakeReadyEvents = 0
    private var rediscoveries = 0
    private var peakHandleCount = 0
    private val presenceStarts = PresenceStartRequests(scope)
    private val commandMutex = Mutex()
    private val disconnects = DeviceDisconnectCoordinator(closeWifi = {}, closeLink = transport::disconnect)
    private val latestConnect = mutableMapOf<String, Int>()
    private val latestDisconnect = mutableMapOf<String, Int>()
    private val latestLoss = mutableMapOf<String, Int>()
    private val dispatches = mutableListOf<Dispatch>()
    private val jobs = mutableListOf<ObservedJob>()
    private val serviceObservers = mutableSetOf<Job>()
    private var executed: Command? = null
    private var nextStart = 0
    private var lastHandledStart = 0
    private val receipts = mutableListOf<Receipt>()
    private val settlements = mutableListOf<DeviceConnectionTerminal>()
    private val navigations = mutableSetOf<String>()
    private val readyPublications = mutableSetOf<String>()
    private val pages = ReplayCamera.entries.associate { it.name to newPage() }
    private var lifetimeJobs: Set<Job> = emptySet()

    private val presence = ServicePresenceCoordinator(
        hasConnectedDevices = { transport.count() > 0 },
        hasAlwaysOnDevices = { dao.getKeepActiveDeviceCount() > 0 },
        isHandleParked = transport::isParked,
        isDeviceKeepActive = dao::isDeviceAlwaysOnEnabled,
        retireParkedHandle = { address ->
            if (transport.retireParked(address)) requests.linkRetired(address)
        },
        onShutdownRequested = { stopService(lastHandledStart) },
    )
    private val service = ServiceConnectionRequests(
        requests = requests,
        demand = ConnectionDemandGate({ transport.count() > 0 }, { dao.getKeepActiveDeviceCount() > 0 }),
        hasConnection = transport::hasHandle,
        onExistingConnection = { address ->
            recordDispatch(address)
            presence.onDeviceAppeared(address)
            if (orchestrator.registry.get(address)?.phase == BleSessionPhase.Error && transport.isConnected(address)) {
                rediscoveries++
                orchestrator.retryDiscoveryAndHandshake(address)
            }
        },
        connect = { address ->
            recordDispatch(address)
            presence.onDeviceAppeared(address)
            orchestrator.onConnectRequested(address)
            transport.open(address, associations.getValue(address))
            null
        },
        onFailure = { address, reason ->
            recordDispatch(address)
            orchestrator.onConnectFailed(address, reason)
        },
        stop = ::stopService,
        watch = { address ->
            val watch = watchDeviceConnection(
                scope, orchestrator.registry, orchestrator.events, address,
                requests.disconnectBelongsToAttempt(address),
            )
            val subscribe: ((DeviceConnectionOutcome) -> Unit) -> Job = { complete ->
                watch(complete).also { observer ->
                    track("receipt observer", observer)
                    serviceObservers += observer
                    observer.invokeOnCompletion { serviceObservers -= observer }
                }
            }
            subscribe
        },
    )

    suspend fun start() {
        for (address in associations.keys) dao.insertDevice(CameraDevice(address))
        dao.afterRead = { address ->
            val pause = pausedReads[address]
            if (pause != null && !pause.entered && pause.readsToSkip-- == 0) {
                pause.entered = true
                pause.gate.await()
            }
        }
        orchestrator.start()
        scope.launch {
            orchestrator.events.collect { event ->
                when (event) {
                    is OrchestratorEvent.HandshakeCompleted -> handshakeReadyEvents++
                    is OrchestratorEvent.DeviceDisconnected -> track("presence disconnect", scope.launch {
                        commandMutex.withLock { presence.onDeviceDisconnected(event.identifier) }
                    })
                    else -> Unit
                }
            }
        }
        test.runCurrent()
        lifetimeJobs = job.children.toSet()
    }

    fun step(event: ReplayEvent) {
        val address = event.camera.name
        val page = pages.getValue(address)
        val association = associations.getValue(address)
        val checkStaleReply = event.action == ReplayAction.LateReply
        val before = if (checkStaleReply) effects() else null
        when (event.action) {
            ReplayAction.Appear -> {
                transport.radioAbsent.remove(address)
                transport.activate(address)
                val request = request(address, DeviceConnectionSource.Presence)
                track("companion appearance", presenceStarts.appeared(association) {
                    requests.submit(request) { enqueue(it); true }
                })
            }
            ReplayAction.Disappear -> {
                presenceStarts.disappeared(association)
                transport.loseLink(address)
                enqueue(request(address, DeviceConnectionSource.PresenceLost))
            }
            ReplayAction.PauseRead -> pausedReads.getOrPut(address) { ReadPause(0) }
            // Photo has two authorization reads before the start is delivered to the service.
            ReplayAction.PauseServiceRead -> pausedReads.getOrPut(address) { ReadPause(2) }
            ReplayAction.ResumeRead -> pausedReads.remove(address)?.gate?.complete(Unit)
            ReplayAction.PauseInsert -> {
                if (dao.insertGate == null) dao.insertGate = CompletableDeferred()
            }
            ReplayAction.ResumeInsert -> releaseInsert()
            ReplayAction.ReplaceStart -> enqueue(request(address, DeviceConnectionSource.Resume))
            ReplayAction.Reassociate -> {
                associations[address] = association + ReplayCamera.entries.size
                presenceStarts.disappeared(association)
                requests.retireAssociation(address, association)
                transport.disconnect(address)
            }
            ReplayAction.Deny -> denied.add(address)
            ReplayAction.Grant -> denied.remove(address)
            ReplayAction.Connect -> page.connect(address, association)
            ReplayAction.Disconnect -> page.disconnect(address, association)
            ReplayAction.Cancel -> {
                page.beginVisit(address, association, "page-$association")
                page.cancelConnecting(address, association)
            }
            ReplayAction.Photo -> page.requestPhotoTransfer(address, association)
            ReplayAction.Abandon -> {
                receipts.lastOrNull { it.request.address == address &&
                    it.request.source == DeviceConnectionSource.Photo && it.terminal == null
                }?.abandoned = true
                page.abandonPhotoTransfer()
            }
            ReplayAction.Navigate -> page.photoReady.value?.let { ready ->
                val entry = receipts.single { it.receipt.requestId == ready.requestId }
                if (page.consumePhotoTransferReady(ready)) {
                    verifyReplay(entry.request.associationId == association, "stale-navigation") { address }
                    verifyReplay(navigations.add(ready.requestId), "duplicate-navigation") { address }
                }
                verifyReplay(!page.consumePhotoTransferReady(ready), "duplicate-navigation") { address }
            }
            ReplayAction.HoldConfig -> transport.holdConfig += address
            ReplayAction.Answer -> transport.answer(address)
            ReplayAction.Timeout -> test.advanceTimeBy(DRAIN_MS)
            ReplayAction.LateReply -> transport.deliverLateReply(address)
            ReplayAction.Tick -> test.advanceTimeBy(20)
        }
        settle()
        if (before != null) {
            verifyReplay(before == effects(), "stale-att-effects") { "Late callback changed $address's effects" }
        }
    }

    private fun enqueue(request: DeviceConnectionRequest) {
        val address = request.address
        val start = ++nextStart
        service.receivedStart(start)
        when (request.source) {
            DeviceConnectionSource.Disconnect -> {
                latestDisconnect[address] = start
                latestConnect[address] = start
                service.receivedDisconnect(address, start)
            }
            DeviceConnectionSource.PresenceLost -> {
                latestLoss[address] = start
                service.receivedDisappearance(address, start)
            }
            else -> {
                if (requests.isAssociated(request) && !requests.isAttemptSuppressed(request)) {
                    latestConnect[address] = start
                }
                service.receivedConnect(request, start)
            }
        }
        track("service command", scope.launch {
            commandMutex.withLock {
                lastHandledStart = start
                executed = Command(request, start)
                try {
                    when (request.source) {
                        DeviceConnectionSource.PresenceLost -> presence.onDeviceDisappeared(
                            address,
                            associationIsCurrent = { requests.isAssociated(request) },
                            startIsCurrent = { service.isCurrentDisappearance(address, start) },
                        )
                        DeviceConnectionSource.Disconnect -> {
                            val current = { service.isCurrentDisconnect(address, start) }
                            if (requests.disconnectIfCurrent(request, current) { true }) {
                                disconnects.disconnect(address) {
                                    requests.finishDisconnect(request, current) {
                                        recordDispatch(address)
                                        orchestrator.onManualDisconnect(address)
                                        transport.disconnect(address)
                                    }
                                }
                                service.stopIfUnneeded(start)
                            } else requests.finishDelivery(request, DeviceConnectionOutcome.Cancelled)
                        }
                        else -> service.connect(request, start)
                    }
                } finally {
                    executed = null
                }
            }
        })
    }

    // stopSelf(startId) only destroys the current service. The test owns the app scope separately.
    private fun stopService(start: Int) {
        if (start == nextStart) serviceObservers.toList().forEach { it.cancel() }
    }

    private fun recordDispatch(address: String) {
        val (request, start) = checkNotNull(executed)
        val row = dao.table.single { it.mac == address }
        val allowedStart = when (request.source) {
            DeviceConnectionSource.Disconnect -> latestDisconnect[address] == start
            DeviceConnectionSource.Presence -> latestConnect[address] == start && (latestLoss[address] ?: 0) <= start
            else -> latestConnect[address] == start
        }
        val current = request.address == address && associations[address] == request.associationId &&
            (request.intentVersion == null || request.intentVersion == row.intentVersion)
        val enabled = row.deviceEnabled == (request.source != DeviceConnectionSource.Disconnect)
        dispatches += Dispatch(address, request.source, start, current && allowedStart && enabled)
    }

    // Replace Android Context and OS APIs at the page boundary. The request owner, Room gates,
    // service dispatch, terminal observer and page receipt/navigation logic are production code.
    private fun newPage(): DeviceDetailViewModel {
        val actions = object : DeviceDetailServiceActions {
            override fun startAlwaysOn(deviceAddress: String) = Unit
            override fun requestShutdown(deviceAddress: String) = Unit
            override fun beginDeviceVisit(deviceAddress: String, associationId: Int?, visitId: String) {
                requests.beginDeviceVisit(deviceAddress, associationId, visitId)
            }

            override fun endDeviceVisit(deviceAddress: String, visitId: String) {
                requests.endDeviceVisit(deviceAddress, visitId)
            }

            override suspend fun cancelAttempt(
                deviceAddress: String,
                associationId: Int?,
                visitId: String,
            ): Boolean = requests.cancelAttempt(deviceAddress, associationId, visitId)

            override fun isConnectionOwnerCurrent(deviceAddress: String, associationId: Int?) =
                associations[deviceAddress] == associationId

            override suspend fun requestConnection(
                deviceAddress: String,
                action: DeviceConnectionAction,
                associationId: Int?,
                requestId: String,
            ): DeviceConnectionReceipt {
                val source = when (action) {
                    DeviceConnectionAction.Connect -> DeviceConnectionSource.Connect
                    DeviceConnectionAction.Disconnect -> DeviceConnectionSource.Disconnect
                    DeviceConnectionAction.Photo -> DeviceConnectionSource.Photo
                }
                var receipt: DeviceConnectionReceipt =
                    DeviceConnectionReceipt.Rejected(requestId, DeviceConnectionRejection.AssociationChanged)
                val request = requests.request(deviceAddress, source, associationId, requestId) ?: return receipt
                val deliver: (DeviceConnectionRequest) -> DeviceConnectionReceipt = { authorized ->
                    requests.deliver(authorized) { enqueue(it); null }
                }
                fun reject(reason: DeviceConnectionRejection) {
                    receipt = DeviceConnectionReceipt.Rejected(requestId, reason)
                }
                if (action == DeviceConnectionAction.Photo) {
                    receipt = requests.joinConnection(request)
                        ?: requests.readyConnection(request).takeIf { orchestrator.registry.get(deviceAddress)?.isLocationReady == true }
                        ?: run {
                            requests.submit(request, onRejected = ::reject) { receipt = deliver(it); true }
                            receipt
                        }
                } else {
                    withContext(IntentWriter(request)) {
                        requests.commitUserIntent(
                            request, enabled = action == DeviceConnectionAction.Connect,
                            onFailure = { reject(DeviceConnectionRejection.Unavailable(it)) },
                            onCommitted = { receipt = deliver(it) },
                        )
                    }
                }
                val record = Receipt(request, receipt)
                receipts += record
                track("receipt wait", scope.launch {
                    record.terminal = receipt.awaitTerminal().also(settlements::add)
                })
                return receipt
            }
        }
        return DeviceDetailViewModel(
            deviceDetailDataSource(dao, requests), actions, orchestrator, clock = test.testScheduler.timeSource,
        )
    }

    private fun request(address: String, source: DeviceConnectionSource): DeviceConnectionRequest =
        checkNotNull(requests.request(address, source, requestId = "${source.name}-${nextStart + 1}-$address"))

    /** Opens the non-persistent visit a composed device page would register from load(). */
    fun beginVisit(camera: ReplayCamera, visitId: String): Boolean =
        requests.beginDeviceVisit(camera.name, associations.getValue(camera.name), visitId)

    fun endVisit(camera: ReplayCamera, visitId: String) {
        requests.endDeviceVisit(camera.name, visitId)
    }

    suspend fun cancelVisit(camera: ReplayCamera, visitId: String): Boolean =
        requests.cancelAttempt(camera.name, associations.getValue(camera.name), visitId)

    fun newRequest(camera: ReplayCamera, source: DeviceConnectionSource): DeviceConnectionRequest =
        request(camera.name, source)

    fun dispatch(request: DeviceConnectionRequest) {
        enqueue(request)
    }

    fun settleNow() {
        test.runCurrent()
    }

    fun bootRequests(): Map<String, DeviceConnectionRequest> = requests.snapshotRequests(DeviceConnectionSource.Boot)

    fun dispatchBoot(candidates: Map<String, DeviceConnectionRequest>) {
        val start = ++nextStart
        service.receivedStart(start)
        service.receivedBatch(candidates, start)
        val request = candidates.values.single()
        track("boot command", scope.launch {
            commandMutex.withLock {
                if (requests.isAssociated(request) && !requests.isAttemptSuppressed(request)) {
                    latestConnect[request.address] = start
                }
                executed = Command(request, start)
                try {
                    service.reconnect(candidates, dao::getAllCameraDevices, start)
                } finally {
                    executed = null
                }
            }
        })
    }

    fun join(request: DeviceConnectionRequest): DeviceConnectionReceipt? = requests.joinConnection(request)

    fun deliver(request: DeviceConnectionRequest): DeviceConnectionReceipt =
        requests.deliver(request) { enqueue(it); null }

    fun device(camera: ReplayCamera): CameraDevice = dao.table.single { it.mac == camera.name }

    fun deviceEvents(camera: ReplayCamera): List<String> = dao.events.filter { it.contains(camera.name) }

    fun dispatchCount(): Int = dispatches.size

    fun lastDispatchAuthorized(): Boolean = dispatches.lastOrNull()?.authorized == true

    fun handleCount(): Int = transport.count()

    /** Makes the next read of [address] suspend until the returned gate is completed. */
    fun pauseReadsOf(camera: ReplayCamera): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        dao.afterRead = { address -> if (address == camera.name) gate.await() }
        return gate
    }

    fun pauseFinalReadOf(camera: ReplayCamera): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        var reads = 0
        dao.afterRead = { address ->
            if (address == camera.name && ++reads == 2) gate.await()
        }
        return gate
    }

    fun resumeReads() {
        dao.afterRead = {}
    }

    private fun track(kind: String, job: Job) {
        val observation = ObservedJob(kind, job)
        jobs += observation
        job.invokeOnCompletion { observation.releases++ }
    }

    private fun settle() {
        test.runCurrent()
        peakHandleCount = maxOf(peakHandleCount, transport.count())
        verifyReplay(transport.overlappingOperations.isEmpty(), "overlapping-att") {
            transport.overlappingOperations.toString()
        }
        verifyReplay(transport.callbacksOnClosedHandles.isEmpty(), "stale-native-callback") {
            transport.callbacksOnClosedHandles.toString()
        }
        verifyReplay(dispatches.all(Dispatch::authorized), "stale-command-effects") {
            dispatches.filterNot(Dispatch::authorized).toString()
        }
        verifyReplay(staleIntentWrites.isEmpty(), "stale-intent-write") { staleIntentWrites.toString() }
        verifyReplay(transport.handles.all { it.opens == 1 && it.closes in 0..1 }, "gatt-release-count") {
            "A native handle opened or closed more than once"
        }
        val readyRounds = summaries.count { " end=ready " in it }
        verifyReplay(handshakeReadyEvents == readyRounds, "handshake-ready-count") {
            "$handshakeReadyEvents ready events for $readyRounds ready rounds"
        }
        verifyReplay(summaries.map(::summaryAttempt).distinct().size == summaries.size, "duplicate-handshake-terminal") {
            summaries.toString()
        }
        verifyReplay(
            receipts.map { it.request.id }.distinct().size == receipts.size &&
                settlements.map { it.requestId }.distinct().size == settlements.size,
            "duplicate-receipt-terminal",
        ) { "Each request must have its own id and a single terminal" }
        for (receipt in receipts) {
            val terminal = receipt.terminal ?: continue
            verifyReplay(terminal.requestId == receipt.request.id, "foreign-receipt-terminal") { receipt.request.source.name }
            verifyReplay(!receipt.abandoned || terminal.outcome == DeviceConnectionOutcome.Cancelled,
                "abandoned-receipt-terminal") { receipt.request.address }
        }
        for ((address, page) in pages) {
            val ready = page.photoReady.value ?: continue
            if (!readyPublications.add(ready.requestId)) continue
            val entry = receipts.single { it.request.id == ready.requestId }
            verifyReplay(
                entry.request.address == address && entry.request.source == DeviceConnectionSource.Photo &&
                    entry.request.associationId == associations[address] &&
                    transport.owner(address) == entry.request.associationId &&
                    entry.terminal?.outcome == DeviceConnectionOutcome.Connected,
                "foreign-photo-ready",
            ) { "Photo readiness for $address did not come from its current ready receipt and handle" }
        }
    }

    suspend fun finish() {
        pausedReads.keys.toList().forEach { pausedReads.remove(it)?.gate?.complete(Unit) }
        releaseInsert()
        test.advanceTimeBy(DRAIN_MS)
        settle()

        for (entry in receipts.filter { transport.isConnected(it.request.address) }) {
            verifyReplay(entry.terminal != null, "unfinished-active-receipt") { entry.request.source.name }
        }
        for (address in associations.keys) transport.disconnect(address)
        settle()

        verifyReplay(receipts.all { it.terminal != null }, "unfinished-receipt") {
            receipts.filter { it.terminal == null }.map { it.request.source }.toString()
        }
        for (entry in receipts) {
            verifyReplay(entry.receipt.awaitTerminal() == entry.terminal, "changed-receipt-terminal") {
                entry.request.source.name
            }
        }
        val rounds = transport.connectedEvents + rediscoveries
        verifyReplay(summaries.size == rounds, "unfinished-handshake") {
            "$rounds rounds, ${summaries.size} terminal summaries"
        }
        verifyReplay(transport.count() == 0 && transport.handles.all { it.closes == 1 && it.pending == null },
            "unreleased-gatt") { "Native GATT handles remain after disconnect" }
        verifyReplay(jobs.all { it.releases == 1 && it.job.isCompleted }, "unreleased-observer-or-command") {
            jobs.filter { it.releases != 1 || !it.job.isCompleted }.map { it.kind }.toString()
        }
        verifyReplay(pages.values.all { it.connection.value.pending == PendingConnection.None &&
            it.viewModelScope.coroutineContext[Job]?.children?.none() == true },
            "unreleased-page-job") { "Page still waiting after receipt settlement" }
        orchestrator.shutdownAll()
        // Let scheduled native replies reach their release point before checking scope children.
        test.advanceTimeBy(2)
        test.runCurrent()
        verifyReplay(location.starts == location.stops && job.children.toSet() == lifetimeJobs, "unreleased-session-job") {
            "${location.starts} location registrations, ${location.stops} releases, " +
                "${job.children.count()} active children (expected ${lifetimeJobs.size} collectors)"
        }
    }

    fun close() {
        pages.values.forEach { it.viewModelScope.cancel() }
        job.cancel()
        test.runCurrent()
    }

    fun assertCoverage() {
        verifyReplay(jobs.any { it.kind == "receipt observer" }, "coverage-observer") { "No service readiness observer" }
        verifyReplay(transport.requiredTimeoutCloses > 0, "coverage-timeout") { "No unanswered required ATT operation" }
        verifyReplay(receipts.any {
            it.receipt is DeviceConnectionReceipt.Accepted && it.receipt.acceptance == DeviceConnectionAcceptance.JoinedAttempt &&
                it.terminal?.outcome == DeviceConnectionOutcome.Cancelled
        }, "coverage-abandon") { "No joined receipt abandoned by the page" }
        verifyReplay(navigations.isNotEmpty(), "coverage-navigation") { "No valid receipt consumed for Photos" }
        verifyReplay(peakHandleCount == 2, "coverage-two-cameras") { "Camera handles never coexisted" }
    }

    fun handshakeSummaries() = summaries.toList()

    private fun releaseInsert() {
        dao.insertGate?.complete(Unit)
        dao.insertGate = null
    }

    private fun effects() = Effects(
        dao.table.toList(), transport.handles.size, dispatches.size, settlements.toList(),
        orchestrator.sessions.value, orchestrator.registry.failures.value, summaries.size, readyPublications.toSet(),
    )

    private data class Effects(
        val rows: List<CameraDevice>,
        val handles: Int,
        val dispatches: Int,
        val settlements: List<DeviceConnectionTerminal>,
        val sessions: Map<String, CameraSession>,
        val failures: Map<String, BleFailure>,
        val summaries: Int,
        val ready: Set<String>,
    )

    private class ReadPause(var readsToSkip: Int) {
        val gate = CompletableDeferred<Unit>()
        var entered = false
    }

    private class IntentWriter(val request: DeviceConnectionRequest) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<IntentWriter>
    }

    private data class Command(val request: DeviceConnectionRequest, val start: Int)
    private data class Dispatch(
        val address: String,
        val source: DeviceConnectionSource,
        val startId: Int,
        val authorized: Boolean,
    )
    private class ObservedJob(val kind: String, val job: Job, var releases: Int = 0)
    private class Receipt(val request: DeviceConnectionRequest, val receipt: DeviceConnectionReceipt) {
        var terminal: DeviceConnectionTerminal? = null
        var abandoned = false
    }

    private class ReplayLocation : LocationSource {
        override val locations = emptyFlow<GeoLocation>()
        var starts = 0
        var stops = 0

        override fun start(): Boolean {
            starts++
            return true
        }

        override fun stop() {
            stops++
        }

        override fun hasPreciseAuthorization() = true
    }

    private companion object {
        const val DRAIN_MS = 31_000L
        fun summaryAttempt(line: String) = line.substringAfter("attempt=").substringBefore(' ')
    }
}
