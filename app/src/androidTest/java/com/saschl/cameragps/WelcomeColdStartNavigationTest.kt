package com.saschl.cameragps

import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.saschl.cameragps.utils.PreferencesManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Device view of the welcome request: the request made in the running process must survive a
 * resume, a rotation and a relaunch without replacing the page under the user.
 *
 * A device test cannot start a second process, so the cold-start half applies the same decision
 * with a fresh [WelcomeColdStartGate] over the same stored preferences.
 */
class WelcomeColdStartNavigationTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val preferences get() = PreferencesManager.getPreferences(context)

    @Before
    fun onboardedWithoutRequests() {
        preferences.edit { clear() }
        PreferencesManager.setFirstLaunchCompleted(context)
    }

    @Test
    fun theRequestWaitsForTheNextColdStart() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        idle()

        // The settings page writes only the request while the navigation tree is running.
        PreferencesManager.showFirstLaunch(preferences)

        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        idle()
        assertRequestStillPending()

        scenario.recreate()
        idle()
        assertRequestStillPending()

        scenario.close()
        val relaunched = ActivityScenario.launch(MainActivity::class.java)
        idle()
        assertRequestStillPending()
        relaunched.close()

        // A new process is the only remaining store for the request.
        assertEquals(
            listOf(AppDestination.Welcome),
            welcomeStartStack(
                preferences = preferences,
                gate = WelcomeColdStartGate(),
                restored = listOf(AppDestination.Devices),
            ),
        )
        assertFalse(PreferencesManager.isWelcomeRedisplayPending(preferences))
    }

    private fun assertRequestStillPending() {
        assertTrue(PreferencesManager.isWelcomeRedisplayPending(preferences))
        assertFalse(PreferencesManager.isFirstLaunch(preferences))
    }

    private fun idle() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }
}
