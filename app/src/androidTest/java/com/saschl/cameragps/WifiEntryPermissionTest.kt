package com.saschl.cameragps

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import com.saschl.cameragps.ui.device.rememberWifiPermissionEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

class WifiEntryPermissionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class Permissions : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry get() = this
        val launches = mutableListOf<Int>()

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            launches += requestCode
        }

        fun complete(index: Int, grants: Map<String, Boolean> = mapOf("wifi" to true)) {
            dispatchResult(launches[index], grants)
        }
    }

    private class EntryModel : ViewModel()

    private val permissions = Permissions()
    private lateinit var model: EntryModel
    private val starts = mutableListOf<Pair<String?, Int>>()
    private val failures = mutableListOf<WifiRemoteFailure>()
    private lateinit var request: (String?) -> Unit
    private var attempt = 1
    private var busy = 0
    private val scenario get() = compose.activityRule.scenario

    private fun install(process: String = "current") {
        scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides permissions) {
                    model = viewModel(viewModelStoreOwner = rememberViewModelStoreOwner()) { EntryModel() }
                    request = rememberWifiPermissionEntry(
                        entryAttempt = { attempt },
                        requiredPermissions = { listOf("wifi") },
                        permissionGranted = { false },
                        onFailure = { failures += it },
                        onBusy = { busy++ },
                        onReady = { host, round, isCurrent ->
                            check(isCurrent())
                            starts += host to round
                        },
                        process = process,
                    )
                    BasicText("Wi-Fi entry")
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun recreationKeepsTheOriginalRequestAndConsumesTheResultOnce() {
        install()
        compose.runOnIdle {
            request("camera.example")
            request(null)
            attempt++
        }
        val original = compose.runOnIdle {
            assertEquals(1, permissions.launches.size)
            model
        }
        scenario.recreate()
        install()
        compose.runOnIdle {
            assertSame(original, model)
            assertEquals(1, permissions.launches.size)
            permissions.complete(0)
            permissions.complete(0)
        }
        compose.runOnIdle {
            assertEquals(1, busy)
            assertEquals(listOf("camera.example" to 1), starts)
            assertEquals(emptyList<WifiRemoteFailure>(), failures)
        }
    }

    @Test
    fun stopRetiresAnUnansweredRequestAndItsLateResultCannotConsumeTheRetry() {
        install()
        compose.runOnIdle { request(null) }
        compose.runOnIdle { assertEquals(1, permissions.launches.size) }
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.onActivity {
            assertEquals(listOf(WifiRemoteFailure.EntryInterrupted), failures)
            assertEquals(emptyList<Pair<String?, Int>>(), starts)
        }
        scenario.moveToState(Lifecycle.State.RESUMED)
        compose.runOnIdle { request("camera.example") }
        compose.runOnIdle {
            assertEquals(2, permissions.launches.size)
            permissions.complete(0)
        }
        compose.runOnIdle {
            assertEquals(emptyList<Pair<String?, Int>>(), starts)
            permissions.complete(1)
        }
        compose.runOnIdle { assertEquals(listOf("camera.example" to 1), starts) }
    }

    @Test
    fun restoredPendingFromAnotherProcessAllowsRetryAndRejectsAnIncompleteResult() {
        install()
        compose.runOnIdle { request(null) }
        compose.runOnIdle { assertEquals(1, permissions.launches.size) }
        scenario.recreate()
        install(process = "replacement")
        compose.runOnIdle {
            assertEquals(listOf(WifiRemoteFailure.EntryInterrupted), failures)
            assertEquals(1, permissions.launches.size)
            request(null)
        }
        compose.runOnIdle {
            assertEquals(2, permissions.launches.size)
            permissions.complete(0)
            permissions.complete(1, emptyMap())
        }
        compose.runOnIdle {
            assertEquals(listOf(WifiRemoteFailure.EntryInterrupted, WifiRemoteFailure.NetworkPermissionDenied), failures)
            assertEquals(emptyList<Pair<String?, Int>>(), starts)
            request(null)
        }
        compose.runOnIdle { permissions.complete(2) }
        compose.runOnIdle { assertEquals(listOf(null to 1), starts) }
    }
}
