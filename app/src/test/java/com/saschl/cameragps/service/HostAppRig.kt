package com.saschl.cameragps.service

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.CameraGpsApplication
import com.sasch.cameragps.sharednew.database.LogDatabase
import com.sasch.cameragps.sharednew.database.getDatabaseBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowService
import timber.log.Timber
import java.time.Duration
import java.util.Collections
import java.util.IdentityHashMap

/**
 * The real app on Robolectric for tests that drive one of its services: [CameraGpsApplication]
 * and, behind it, the real [AppServices].
 *
 * Two things the app relies on a device need a stand-in on the host:
 * - Robolectric's main thread runs only what it is told to run, and its clock stands still until
 *   it is moved. [await] and [settle] do both and give the other threads their turn in between.
 * - The app keeps one database for the whole process. A rig created with `withDatabase` hands that
 *   accessor an instance of its own, on the same bundled driver the app ships with.
 *
 * What the rig hands out, it takes back in [close], whether the test ended normally or with a
 * failure: the services started through [startService] are destroyed, the app's graphs — the ones
 * a test registered with [ownGraph] and the app's own, once it has one — and the lifecycle scopes
 * of lifecycle services are cancelled and waited for, every database instance the app was handed
 * meanwhile is closed, and what the accessor held before the rig came is put back. [endProcess] is
 * the end of a process in between: the database
 * the app has is closed and forgotten, and whatever runs next (see [database]) opens the file
 * again; that next instance is closed by [close] as well.
 *
 * What the app writes into the run log through Timber is collected in [logs].
 */
internal class HostAppRig(
    private val withDatabase: Boolean = false,
    private val cancelTimeoutMs: Long = 2_000,
    private val closeDatabase: (LogDatabase) -> Unit = LogDatabase::close,
    /**
     * How long service jobs that outlived [cancelTimeoutMs] are still waited for before [close]
     * leaves the databases they might use open. Default is twice the cancel deadline (at least
     * 500 ms, so a lowered test deadline still leaves room for controlled work to finish).
     */
    private val serviceGraceMs: Long = maxOf(cancelTimeoutMs * 2, 500),
    /** Test-only hook invoked when [close] enters the service grace wait after [cancelTimeoutMs]. */
    private val onServiceTimeout: () -> Unit = {},
) {
    val app: CameraGpsApplication = ApplicationProvider.getApplicationContext()

    private val main = shadowOf(Looper.getMainLooper())
    private val lines = ArrayList<String>()
    private val tree = object : Timber.Tree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            if (priority >= Log.INFO) synchronized(lines) { lines += message }
        }
    }
    private val databaseField = LogDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }
    private val previousDatabase: LogDatabase? = if (withDatabase) databaseField.get(null) as LogDatabase? else null

    /** Every database instance the app was handed while this rig lives, told apart by identity. */
    private val trackedDatabases = Collections.newSetFromMap(IdentityHashMap<LogDatabase, Boolean>())

    /** The instances among those that [close] or [endProcess] has closed already. */
    private val closedDatabases = Collections.newSetFromMap(IdentityHashMap<LogDatabase, Boolean>())

    /** The app's graphs a test built for its own, to be cancelled and waited for by [close]. */
    private val ownedGraphs = ArrayList<AppServices>()

    private val started = ArrayList<ServiceController<*>>()

    /** Work scopes of the services in [started], to be cancelled and waited for by [close]. */
    private val serviceScopes = ArrayList<CoroutineScope>()

    /** Services among [started] whose [ServiceController.destroy] completed. */
    private val destroyedServices = Collections.newSetFromMap(IdentityHashMap<ServiceController<*>, Boolean>())

    init {
        Timber.plant(tree)
        if (withDatabase) {
            val initial = getDatabaseBuilder(app)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .build()
            trackedDatabases += initial
            databaseField.set(null, initial)
        }
        // The service keeps this flag for other components; another test's service may have left it set.
        LocationSenderService.isRunning = false
    }

    fun grant(vararg permissions: String): Unit = shadowOf(app).grantPermissions(*permissions)

    fun deny(vararg permissions: String): Unit = shadowOf(app).denyPermissions(*permissions)

    fun <T : Service> startService(type: Class<T>, intent: Intent?): T {
        val controller = Robolectric.buildService(type, intent).create()
        started += controller
        val service = controller.get()
        if (service is LifecycleService) serviceScopes += service.lifecycleScope
        if (service is CameraDeviceCompanionService) serviceScopes += service.serviceScope()
        return service
    }

    /** The database instance the app shares right now, or `null` when this process has none. */
    fun database(): LogDatabase? = databaseField.get(null) as LogDatabase?

    /** The database instance the app shared before this rig was created, to be put back by [close]. */
    fun databaseSharedBefore(): LogDatabase? = previousDatabase

    /**
     * Registers an app graph the test built for its own ([AppServices] over [app]), so that
     * [close] cancels it and waits for its work to end, as it does for the app's own graph.
     */
    fun ownGraph(graph: AppServices): AppServices = graph.also { ownedGraphs += it }

    /**
     * The end of a process, as far as the app's data can see it on the host. The graphs named in
     * [endingGraphs] stop first and their work is waited for; then every database instance the app
     * was handed — this rig's own and any a rebuilt process opened since — is closed, and the
     * accessor is emptied, as it would be with the process gone. What was written through them is
     * on disk, and whatever runs next opens the same file again ([database] shows it). Only for a
     * rig created with `withDatabase`.
     */
    fun endProcess(vararg endingGraphs: AppServices) {
        check(withDatabase) { "only a rig created with `withDatabase` has a process database to end" }
        cancelAndWait(endingGraphs.toList()).failureMessage?.let { throw IllegalStateException(it) }
        var firstFailure: Throwable? = null
        try {
            runCatching { remember(database()) }.onFailure { firstFailure = it }
            trackedDatabases.toList().forEach { instance ->
                runCatching { closeOnce(instance) }.onFailure { if (firstFailure == null) firstFailure = it }
            }
        } finally {
            databaseField.set(null, null)
        }
        firstFailure?.let { throw it }
    }

    /** Everything the app has posted to the notification manager so far. */
    fun postedNotifications(): List<Notification> =
        shadowOf(app.getSystemService<NotificationManager>()!!).getAllNotifications()

    /**
     * Runs the main thread, moving its clock forward 50 ms at a time, until [condition] holds.
     * The limit is wall-clock time; how far the main thread's clock has moved by then depends on
     * how fast the host runs.
     */
    fun await(timeoutMs: Long = 5_000, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            main.idle()
            if (condition()) return true
            if (System.nanoTime() >= deadline) return false
            main.idleFor(Duration.ofMillis(50))
            Thread.sleep(5)
        }
    }

    /**
     * Gives the app [timeoutMs] of wall-clock time, the main thread's clock moving along with it,
     * in which something unwelcome could happen.
     */
    fun settle(timeoutMs: Long = 1_000) {
        await(timeoutMs) { false }
    }

    /** Takes the next service start the app has handed the system, without waiting for one. */
    fun startedRequest(): Intent? = shadowOf(app).nextStartedService

    fun logs(): List<String> = synchronized(lines) { lines.toList() }

    /**
     * Takes back everything the rig handed out; see the class description for the order. The
     * steps run one after the other even when one of them throws, so that a service that will not
     * be destroyed does not keep the databases open or the accessor from being restored; the first
     * failure is thrown at the end.
     *
     * A database that a service job may still use stays open, and the failure says so and names
     * the instances. That is read off the jobs themselves once the wait for them is over, whether
     * the wait ended by its grace deadline or because something threw on the main thread, so a
     * wait that did not run its course does not get the databases closed underneath the jobs.
     */
    fun close() {
        var firstFailure: Throwable? = null
        fun step(block: () -> Unit) {
            runCatching(block).onFailure { if (firstFailure == null) firstFailure = it }
        }
        try {
            started.asReversed().forEach { controller ->
                if (controller !in destroyedServices) {
                    step {
                        controller.destroy()
                        destroyedServices += controller
                    }
                }
            }
            if (withDatabase) step { remember(database()) }
            var cancel = CancelOutcome()
            var cancelStepFailure: Throwable? = null
            runCatching {
                val graphs = buildList {
                    addAll(ownedGraphs)
                    app.initializedServicesOrNull()?.let(::add)
                }
                cancel = cancelAndWait(graphs, serviceScopes) {
                    if (withDatabase) databaseField.set(null, previousDatabase)
                    onServiceTimeout()
                }
            }.onFailure { cancelStepFailure = it }
            if (withDatabase) step { remember(database()) }
            // Read off the jobs themselves once the wait for them is over, however it ended: the
            // failure the wait reported, or the one its step threw with before it could report.
            val cause = cancel.waitFailure ?: cancelStepFailure
            val running = serviceJobs().filterNot { it.isCompleted }
            val failure = cancelFailureMessage(cancel.failureMessage, running, cause)
            val earlierFailure = firstFailure
            if (failure != null) {
                val reported = IllegalStateException(failure, cause)
                if (earlierFailure == null) {
                    firstFailure = reported
                } else {
                    // After an earlier failure: hung off it, so that neither is lost.
                    earlierFailure.addSuppressed(reported)
                }
            } else if (cancelStepFailure != null) {
                if (earlierFailure == null) {
                    firstFailure = cancelStepFailure
                } else {
                    earlierFailure.addSuppressed(cancelStepFailure)
                }
            }
            step { LocationSenderService.isRunning = false }
            if (withDatabase && running.isEmpty()) {
                trackedDatabases.toList().forEach { instance ->
                    step { closeOnce(instance) }
                }
            }
        } finally {
            // Whatever happened above, the accessor holds again what it held before this rig came.
            if (withDatabase) databaseField.set(null, previousDatabase)
            Timber.forest().filter { it === tree || it === app.logTree || it is Timber.DebugTree }.forEach { Timber.uproot(it) }
        }
        firstFailure?.let { throw it }
    }

    /** What [close] knows about its cancel step once [cancelAndWait] has returned or thrown. */
    private class CancelOutcome(val failureMessage: String? = null, val waitFailure: Throwable? = null)

    private fun serviceJobs(): List<Job> = serviceScopes.mapNotNull { it.coroutineContext[Job] }

    /**
     * The failure [close] reports for its cancel step. Service jobs still running are what keeps
     * their databases open, so they are named; [cause] is what ended the wait for them when that
     * was not its deadline.
     */
    private fun cancelFailureMessage(cancelFailure: String?, running: List<Job>, cause: Throwable?): String? {
        if (running.isEmpty()) return cancelFailure
        val skipped = trackedDatabases.filter { it !== previousDatabase && it !in closedDatabases }
        val names = skipped.joinToString { "LogDatabase@${Integer.toHexString(System.identityHashCode(it))}" }
        val why = if (cause == null) {
            "did not finish within the $serviceGraceMs ms grace period"
        } else {
            "were still running when the wait for them failed: $cause"
        }
        val leftOpen = "left ${skipped.size} database instance(s) open because service jobs $why: $names"
        return if (cancelFailure == null) leftOpen else "$cancelFailure; $leftOpen"
    }

    /**
     * Cancels the scopes of [graphs] and the [serviceScopes], and waits — running the main thread
     * as it goes, because their work is confined to it — until the scopes' own jobs have completed.
     * When service jobs outlive [cancelTimeoutMs], calls [onServiceTimeout] before waiting up to
     * [serviceGraceMs] more for those jobs; reports the deadline either way, and — when something
     * threw on the main thread during that grace wait — the jobs are left as they are and the
     * thrower is reported instead of the wait's outcome. What the jobs are up to after the wait is
     * for the caller to read off them. Not waited for: work launched on a scope of its own that is
     * neither a graph nor a service work scope.
     */
    private fun cancelAndWait(
        graphs: List<AppServices>,
        serviceScopes: List<CoroutineScope> = emptyList(),
        onServiceTimeout: () -> Unit = {},
    ): CancelOutcome {
        val scopes = graphs.distinct().map { it.scope } + serviceScopes
        val jobs = scopes.mapNotNull { it.coroutineContext[Job] }
        val serviceJobs = serviceScopes.mapNotNull { it.coroutineContext[Job] }
        scopes.forEach { it.cancel() }
        main.idle()
        if (jobs.isEmpty()) {
            return CancelOutcome()
        }
        val stopped = await(timeoutMs = cancelTimeoutMs) { jobs.all { it.isCompleted } }
        if (stopped) {
            main.idle()
            return CancelOutcome()
        }
        val label = if (serviceScopes.isEmpty()) "AppServices scopes" else "AppServices and service scopes"
        val failure = "$label did not finish cancelling within $cancelTimeoutMs ms"
        // The graph jobs' deadline ends the wait where it stands, as it did before service scopes
        // were waited for: nothing more is run on the main thread past it.
        if (serviceJobs.all { it.isCompleted }) {
            return CancelOutcome(failureMessage = failure)
        }
        val graceFailure = runCatching {
            onServiceTimeout()
            await(timeoutMs = serviceGraceMs) { serviceJobs.all { it.isCompleted } }
        }.exceptionOrNull()
        return CancelOutcome(failureMessage = failure, waitFailure = graceFailure)
    }

    /** Notes a database instance the app was handed, to be closed by [close] or [endProcess]. */
    private fun remember(instance: LogDatabase?) {
        if (instance != null && instance !== previousDatabase) trackedDatabases += instance
    }

    /** Closes an instance the rig is responsible for, once, leaving the one it found in place. */
    private fun closeOnce(instance: LogDatabase) {
        if (instance === previousDatabase || instance in closedDatabases) return
        closeDatabase(instance)
        closedDatabases += instance
    }
}

/**
 * Robolectric's own service shadow takes every `startForeground()`. Since Android 14 the platform
 * refuses a foreground service of the location type while the app holds no location permission,
 * and that refusal is what the service's missing-permission path is written for.
 *
 * Only that rule is added. A missing notification permission does not keep a service from the
 * foreground on a device either; it only keeps its notification from being shown.
 */
@Implements(Service::class)
class LocationForegroundServiceTypeShadow : ShadowService() {
    companion object { var restricted = false }
    @Implementation(minSdk = 34)
    override fun startForeground(id: Int, notification: Notification, foregroundServiceType: Int) {
        if (restricted) throw android.app.ForegroundServiceStartNotAllowedException("start restricted")
        val app = RuntimeEnvironment.getApplication()
        val located = listOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION).any {
            ContextCompat.checkSelfPermission(app, it) == PackageManager.PERMISSION_GRANTED
        }
        if (foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION != 0 && !located) {
            throw SecurityException("Starting FGS with type location requires location permissions")
        }
        super.startForeground(id, notification, foregroundServiceType)
    }
}
