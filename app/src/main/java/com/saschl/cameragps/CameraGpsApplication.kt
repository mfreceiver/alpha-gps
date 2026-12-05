package com.saschl.cameragps

import android.app.Application
import android.content.pm.ApplicationInfo
import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.PlatformLogger
import com.saschl.cameragps.service.FileTree
import com.saschl.cameragps.service.GlobalExceptionHandler
import com.saschl.cameragps.service.TimberLogger
import com.saschl.cameragps.utils.PreferencesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One welcome decision per process: only the first navigation tree that installs may act on a
 * pending "show the welcome screen again" request. A configuration change or a second activity in
 * the same process gets a new navigation tree but not a new decision; a component that starts the
 * process without a UI (the companion service, for example) never composes and never claims it.
 */
internal class WelcomeColdStartGate {
    private val claimed = AtomicBoolean(false)

    /** True for exactly one caller per process. */
    fun claim(): Boolean = claimed.compareAndSet(false, true)
}

/**
 * Process entry point: one-time logging setup and the
 * app-scoped service graph ([AppServices]). Application.onCreate precedes every
 * other component, so the init blocks previously duplicated across the
 * activity, services and receivers live only here.
 */
class CameraGpsApplication : Application() {

    val logTree = FileTree()
    lateinit var preferencesLoaded: Job
        private set

    private val servicesDelegate = lazy { AppServices(this) }

    /** The app's one graph, built the first time something asks for it. */
    val services: AppServices by servicesDelegate

    /**
     * The app's graph, but only once it has been built: `null` while nothing has asked for it yet.
     * For tests that have to stop whatever the app started, without starting anything themselves.
     */
    internal fun initializedServicesOrNull(): AppServices? =
        if (servicesDelegate.isInitialized()) servicesDelegate.value else null

    /**
     * The welcome decision of this process. Memory only: the request itself lives in the
     * preferences, so it survives until the cold start that shows the welcome page.
     */
    internal val welcomeColdStart = WelcomeColdStartGate()

    override fun onCreate() {
        super.onCreate()

        Timber.plant(logTree)
        // A debuggable build also mirrors the log to logcat, for `adb logcat -s AlphaScene,AlphaBackdrop`.
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (debuggable) Timber.plant(Timber.DebugTree())
        preferencesLoaded = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            logTree.setMinPriority(PreferencesManager.logLevel(this@CameraGpsApplication))
        }
        // Route shared logs into the in-app process-local buffer and the Timber trees; trees
        // own their thresholds. A release build keeps logcat through the platform logger. A
        // debuggable build reaches logcat through the DebugTree planted above instead, so each
        // line is written once.
        if (debuggable) {
            KmLogging.setLoggers(TimberLogger())
        } else {
            KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)), TimberLogger())
        }

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(GlobalExceptionHandler(defaultHandler))
    }
}
