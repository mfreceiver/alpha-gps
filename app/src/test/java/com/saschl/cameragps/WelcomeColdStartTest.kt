package com.saschl.cameragps

import androidx.navigation3.runtime.NavKey
import com.saschl.cameragps.utils.MemoryPreferences
import com.saschl.cameragps.utils.PreferencesManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cold-start decision behind the welcome page: a redisplay request is stored apart from the
 * first-launch state, only the first navigation tree of a process applies it, and applying it
 * turns the request into ordinary unfinished onboarding.
 */
class WelcomeColdStartTest {

    private val restored = listOf(AppDestination.Devices, AppDestination.Settings)

    @Test
    fun aFreshInstallStartsOnWelcome() {
        val preferences = MemoryPreferences()

        assertEquals(
            listOf(AppDestination.Welcome),
            welcomeStartStack(preferences, WelcomeColdStartGate(), emptyList()),
        )
    }

    @Test
    fun anOldVersionWithoutTheRequestStartsOnTheDeviceList() {
        val preferences = MemoryPreferences(PreferencesManager.KEY_FIRST_LAUNCH to false)
        val before = preferences.all

        assertEquals(
            listOf(AppDestination.Devices),
            welcomeStartStack(preferences, WelcomeColdStartGate(), emptyList()),
        )
        assertEquals(before, preferences.all)
    }

    @Test
    fun anUnfinishedOldVersionStartsOnWelcome() {
        val preferences = MemoryPreferences(PreferencesManager.KEY_FIRST_LAUNCH to true)

        assertEquals(
            listOf(AppDestination.Welcome),
            welcomeStartStack(preferences, WelcomeColdStartGate(), emptyList()),
        )
    }

    @Test
    fun aCompletedOnboardingKeepsTheRestoredStack() {
        val preferences = MemoryPreferences(PreferencesManager.KEY_FIRST_LAUNCH to false)
        val before = preferences.all

        assertEquals(restored, welcomeStartStack(preferences, WelcomeColdStartGate(), restored))
        assertEquals(before, preferences.all)
    }

    @Test
    fun aRequestReplacesTheRestoredStackWithTheWelcomePage() {
        val preferences = MemoryPreferences(PreferencesManager.KEY_FIRST_LAUNCH to false)
        PreferencesManager.showFirstLaunch(preferences)

        assertEquals(
            listOf(AppDestination.Welcome),
            welcomeStartStack(preferences, WelcomeColdStartGate(), restored),
        )
        assertTrue(PreferencesManager.isFirstLaunch(preferences))
        assertFalse(PreferencesManager.isWelcomeRedisplayPending(preferences))
    }

    @Test
    fun aRequestWaitsOutTheRunningProcess() {
        val preferences = MemoryPreferences(PreferencesManager.KEY_FIRST_LAUNCH to false)
        val process = WelcomeColdStartGate()
        assertEquals(restored, welcomeStartStack(preferences, process, restored))
        PreferencesManager.showFirstLaunch(preferences)

        // Resuming, rotating, starting a second activity or reopening without a saved stack all
        // ask again; the running process keeps its tree and the pending request.
        assertEquals(restored, welcomeStartStack(preferences, process, restored))
        assertEquals(
            listOf(AppDestination.Devices),
            welcomeStartStack(preferences, process, emptyList()),
        )
        assertEquals(restored, welcomeStartStack(preferences, process, restored))
        assertTrue(PreferencesManager.isWelcomeRedisplayPending(preferences))

        // The next cold start applies it.
        assertEquals(
            listOf(AppDestination.Welcome),
            welcomeStartStack(preferences, WelcomeColdStartGate(), restored),
        )
        assertFalse(PreferencesManager.isWelcomeRedisplayPending(preferences))
    }

    @Test
    fun aProcessThatDiesAfterTheDecisionStillLandsOnWelcome() {
        val preferences = MemoryPreferences(PreferencesManager.KEY_FIRST_LAUNCH to false)
        PreferencesManager.showFirstLaunch(preferences)
        assertEquals(
            listOf(AppDestination.Welcome),
            welcomeStartStack(preferences, WelcomeColdStartGate(), restored),
        )
        val written = preferences.all

        // A new process restores the stack from before the decision; unfinished onboarding wins
        // and nothing is written again.
        assertEquals(
            listOf(AppDestination.Welcome),
            welcomeStartStack(preferences, WelcomeColdStartGate(), restored),
        )
        assertEquals(written, preferences.all)
    }

    @Test
    fun repeatedRequestsMerge() {
        val preferences = MemoryPreferences()
        PreferencesManager.showFirstLaunch(preferences)
        PreferencesManager.showFirstLaunch(preferences)

        assertEquals(
            mapOf(PreferencesManager.KEY_WELCOME_REDISPLAY_PENDING to true),
            preferences.all,
        )
    }

    @Test
    fun theInstalledStackIsTrimmedToTheDecision() {
        val preferences = MemoryPreferences(PreferencesManager.KEY_FIRST_LAUNCH to false)
        PreferencesManager.showFirstLaunch(preferences)
        val stack: MutableList<NavKey> = mutableListOf(
            AppDestination.Devices,
            AppDestination.Settings,
            AppDestination.Logs,
        )

        installWelcomeStart(stack, preferences, WelcomeColdStartGate())

        assertEquals(listOf(AppDestination.Welcome), stack)
    }

    @Test
    fun aLaterTreeDoesNotRewriteTheInstalledStack() {
        val preferences = MemoryPreferences(PreferencesManager.KEY_FIRST_LAUNCH to false)
        val process = WelcomeColdStartGate()
        val stack: MutableList<NavKey> = mutableListOf(
            AppDestination.Devices,
            AppDestination.Settings,
            AppDestination.Logs,
        )
        installWelcomeStart(stack, preferences, process)
        PreferencesManager.showFirstLaunch(preferences)
        val before = preferences.all

        installWelcomeStart(stack, preferences, process)

        assertEquals(
            listOf(AppDestination.Devices, AppDestination.Settings, AppDestination.Logs),
            stack,
        )
        assertEquals(before, preferences.all)
    }
}
