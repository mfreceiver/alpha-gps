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
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.saschl.cameragps.CameraGpsApplication
import com.sasch.cameragps.sharednew.database.LogDatabase
import com.sasch.cameragps.sharednew.database.getDatabaseBuilder
import kotlinx.coroutines.Dispatchers
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowService
import timber.log.Timber
import java.time.Duration

/**
 * The real app on Robolectric for tests that drive one of its services: [CameraGpsApplication]
 * and, behind it, the real [AppServices].
 *
 * Two things the app relies on a device need a stand-in on the host:
 * - Robolectric's main thread runs only what it is told to run, and its clock stands still until
 *   it is moved. [await] and [settle] do both and give the other threads their turn in between.
 * - The app keeps one database for the whole process. A rig created with `withDatabase` hands that
 *   accessor an instance of its own, on the same bundled driver the app ships with, for the
 *   duration of the test and puts back what was there before.
 *
 * What the app writes into the run log through Timber is collected in [logs]. Services started
 * through [startService] are destroyed by [close], as the system would do after the test.
 */
internal class HostAppRig(private val withDatabase: Boolean = false) {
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
    private var installedDatabase: LogDatabase? = null
    private val started = ArrayList<ServiceController<*>>()

    init {
        Timber.plant(tree)
        if (withDatabase) {
            installedDatabase = getDatabaseBuilder(app)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .build()
            databaseField.set(null, installedDatabase)
        }
        // The service keeps this flag for other components; another test's service may have left it set.
        LocationSenderService.isRunning = false
    }

    fun grant(vararg permissions: String): Unit = shadowOf(app).grantPermissions(*permissions)

    fun deny(vararg permissions: String): Unit = shadowOf(app).denyPermissions(*permissions)

    fun <T : Service> startService(type: Class<T>, intent: Intent?): T {
        val controller = Robolectric.buildService(type, intent).create()
        started += controller
        return controller.get()
    }

    /** The database instance the app shares right now, or `null` when this process has none. */
    fun database(): LogDatabase? = databaseField.get(null) as LogDatabase?

    /**
     * The end of a process, as far as the app's data can see it on the host: the database this rig
     * handed the app is closed and forgotten, as it would be with the process gone. What was written
     * through it is on disk, and whatever runs next opens the same file again. Only for a rig created
     * with `withDatabase`.
     */
    fun endProcess() {
        check(withDatabase) { "only a rig created with `withDatabase` has a process database to end" }
        main.idle()
        installedDatabase?.close()
        installedDatabase = null
        databaseField.set(null, null)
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

    fun close() {
        started.asReversed().forEach { it.destroy() }
        main.idle()
        LocationSenderService.isRunning = false
        // The instance is left open: the app of this test may still be writing to it in the
        // background. It is only taken out if it is still the one this rig put in.
        if (installedDatabase != null && databaseField.get(null) === installedDatabase) {
            databaseField.set(null, previousDatabase)
        }
        Timber.forest().filter { it === tree || it === app.logTree || it is Timber.DebugTree }.forEach { Timber.uproot(it) }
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
    @Implementation(minSdk = 34)
    override fun startForeground(id: Int, notification: Notification, foregroundServiceType: Int) {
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
