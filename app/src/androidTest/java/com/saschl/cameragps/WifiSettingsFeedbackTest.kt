package com.saschl.cameragps

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.review_vpn_unavailable
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteVisit
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import com.saschl.cameragps.ui.device.openVpnSettings
import com.saschl.cameragps.ui.device.rememberVpnSettingsAction
import com.saschl.cameragps.ui.device.rememberWifiMessages
import org.jetbrains.compose.resources.stringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Stands in for the system: records what was asked, and refuses like a missing or closed screen. */
private class SettingsContext(base: Context, private val refusal: (() -> Exception)? = null) :
    ContextWrapper(base) {
    val launched = mutableListOf<Intent>()

    override fun startActivity(intent: Intent) {
        launched += intent
        refusal?.let { throw it() }
    }
}

/**
 * Both Wi-Fi pages open the system VPN settings through the same helper, so a screen that cannot
 * open is said once in the page's own message queue for either purpose, and nothing is said when
 * the screen opens. The VPN-blocked failure card itself needs a camera and is covered by the
 * shared connection-overlay tests.
 */
class WifiSettingsFeedbackTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private class Actions {
        lateinit var browse: () -> Unit
        lateinit var remote: () -> Unit
        lateinit var browseMessages: GlassSnackbarHostState
        lateinit var remoteMessages: GlassSnackbarHostState
        lateinit var unavailable: String
    }

    /** Gives both purposes a page action over the same settings context and waits for them. */
    private fun install(context: Context, actions: Actions) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val browseMessages = rememberWifiMessages(WifiRemoteVisit("settings-camera", WifiSessionPurpose.Browse))
                val remoteMessages =
                    rememberWifiMessages(WifiRemoteVisit("settings-camera", WifiSessionPurpose.RemoteControl))
                val browseAction = rememberVpnSettingsAction(context, browseMessages)
                val remoteAction = rememberVpnSettingsAction(context, remoteMessages)
                val unavailable = stringResource(Res.string.review_vpn_unavailable)
                LaunchedEffect(Unit) {
                    actions.browse = browseAction
                    actions.remote = remoteAction
                    actions.browseMessages = browseMessages
                    actions.remoteMessages = remoteMessages
                    actions.unavailable = unavailable
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun vpnSettingsFailureIsReportedByBothPurposes() =
        refusedVpnSettingsAreReportedByBothPurposes { ActivityNotFoundException() }

    @Test
    fun vpnSettingsBlockedByPolicyIsReportedByBothPurposes() =
        refusedVpnSettingsAreReportedByBothPurposes { SecurityException() }

    /**
     * Each refusal gets its own activity. [install] hands the page actions to the caller from a
     * LaunchedEffect that runs once per composition, so a second install on the same activity
     * would leave the second set of actions uninitialised.
     */
    private fun refusedVpnSettingsAreReportedByBothPurposes(refusal: () -> Exception) {
        val context = SettingsContext(compose.activity, refusal)
        val actions = Actions()
        install(context, actions)

        compose.runOnIdle { actions.browse() }
        compose.runOnIdle { actions.remote() }
        compose.waitForIdle()

        assertEquals(2, context.launched.size)
        assertTrue(context.launched.all { it.action == Settings.ACTION_VPN_SETTINGS })
        assertEquals(actions.unavailable, actions.browseMessages.current?.message)
        assertEquals(actions.unavailable, actions.remoteMessages.current?.message)
    }

    @Test
    fun vpnSettingsThatOpenAreSilent() {
        val context = SettingsContext(compose.activity)
        assertTrue(compose.activity.openVpnSettings { context.startActivity(it) })
        assertEquals(listOf(Settings.ACTION_VPN_SETTINGS), context.launched.map { it.action })

        val actions = Actions()
        install(context, actions)
        compose.runOnIdle {
            actions.browse()
            actions.remote()
        }
        compose.waitForIdle()
        assertEquals(3, context.launched.size)
        assertNull(actions.browseMessages.current)
        assertNull(actions.remoteMessages.current)
    }
}
