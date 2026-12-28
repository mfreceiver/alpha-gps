package com.saschl.cameragps.ui.permissions

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.step1_granted
import cameragps.sharednew.generated.resources.step2_title
import com.saschl.cameragps.ui.EnhancedLocationPermissionBox
import com.saschl.cameragps.utils.PreferencesManager
import org.jetbrains.compose.resources.stringResource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class LocationPermissionBoxTest {
    @get:Rule
    val compose = createComposeRule(ComposeUiTestConfig())

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var previouslyIgnored = false

    @Before
    fun grantForegroundPermissions() {
        previouslyIgnored = PreferencesManager.isPermissionsIgnored(context)
        PreferencesManager.setPermissionsIgnored(context, false)
        // The gate under test needs the background grant to be absent. An install over an earlier
        // build keeps the grant that build was given, and the test process cannot take it away
        // from itself: the system ends the app's processes after a revoke. So the Gradle task
        // revokeBackgroundLocationBeforeDeviceTests takes it back before the runner starts, and
        // the test only checks that starting state (see its first assertion).
        val permissions = buildList {
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissions.forEach {
            val result =
                instrumentation.uiAutomation.executeShellCommand("pm grant ${context.packageName} $it")
            ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader().use { output ->
                assertEquals("", output.readText().trim())
            }
        }
    }

    @After
    fun restoreIgnoredPreference() {
        PreferencesManager.setPermissionsIgnored(context, previouslyIgnored)
    }

    @Test
    fun foregroundGrantRequiresSeparateBackgroundAccess() {
        assertEquals(
            "Run with background location ungranted to exercise the permission gate",
            PackageManager.PERMISSION_DENIED,
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ),
        )
        lateinit var foregroundGranted: String
        lateinit var backgroundStep: String
        compose.setContent {
            foregroundGranted = stringResource(Res.string.step1_granted)
            backgroundStep = stringResource(Res.string.step2_title)
            MaterialTheme {
                EnhancedLocationPermissionBox { Text("Permission-gated content") }
            }
        }
        compose.onNodeWithText("Permission-gated content").assertDoesNotExist()
        compose.onNodeWithText(foregroundGranted).assertIsDisplayed()
        compose.onNodeWithText(backgroundStep).assertIsDisplayed()
    }
}
