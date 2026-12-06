package com.sasch.cameragps.sharednew.ui.device

import android.content.ContentResolver
import android.content.res.Configuration
import android.os.LocaleList
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZonedDateTime
import java.util.TimeZone

/**
 * The time the camera model was last read is shown in the language the app runs in: switching the
 * app language changes the month name with it, while the owner's 12 / 24 hour choice and the date
 * part (month and day) stay as they are.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceInfoReadTimeComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var configurationLocales by mutableStateOf(LocaleList.forLanguageTags("en-US"))
    private lateinit var previousZone: TimeZone
    private var previousHourFormat: String? = null
    private lateinit var previousLocales: LocaleList

    @Before
    fun pinTheClockSettings() {
        previousZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        previousHourFormat = Settings.System.getString(clockSettings(), Settings.System.TIME_12_24)
        previousLocales = LocaleList.getDefault()
        useHourFormat("24")
    }

    @After
    fun restoreTheClockSettings() {
        TimeZone.setDefault(previousZone)
        Settings.System.putString(clockSettings(), Settings.System.TIME_12_24, previousHourFormat)
        LocaleList.setDefault(previousLocales)
    }

    @Test
    fun theMonthFollowsTheAppLanguage() {
        openTheScreenIn("en-US")
        assertTime("Dec 6, 08:05")

        switchLanguage("de-DE")
        assertTime("6. Dez., 08:05")

        switchLanguage("ja-JP")
        assertTime("12月6日 8:05")
    }

    @Test
    fun theMonthFollowsConfigurationEvenWhenProcessDefaultStaysEnglish() {
        LocaleList.setDefault(LocaleList.forLanguageTags("en-US"))
        configurationLocales = LocaleList.forLanguageTags("en-US")
        setObservableContent()
        assertTime("Dec 6, 08:05")

        // Only the screen configuration changes; the process default stays en-US. Reading only
        // Locale.current / process defaults would stay on Dec 6, 08:05 and fail this check.
        compose.runOnIdle { configurationLocales = LocaleList.forLanguageTags("zh-CN") }
        assertTime("12月6日 08:05")

        compose.runOnIdle { configurationLocales = LocaleList.forLanguageTags("de-DE") }
        assertTime("6. Dez., 08:05")
    }

    @Test
    fun emptyConfigurationLocalesFallsBackToProcessDefault() {
        LocaleList.setDefault(LocaleList.forLanguageTags("de-DE"))
        configurationLocales = LocaleList.getEmptyLocaleList()
        setObservableContent()
        assertTime("6. Dez., 08:05")
    }

    @Test
    fun theOwnersTwelveHourChoiceIsKept() {
        useHourFormat("12")
        openTheScreenIn("en-US")

        assertTime("Dec 6, 8:05 AM")
    }

    private fun useHourFormat(setting: String) {
        Settings.System.putString(clockSettings(), Settings.System.TIME_12_24, setting)
    }

    private fun clockSettings(): ContentResolver = RuntimeEnvironment.getApplication().contentResolver

    private fun openTheScreenIn(tag: String) {
        applyLanguage(tag)
        setObservableContent()
    }

    private fun setObservableContent() {
        compose.setContent {
            // Update LocalConfiguration in the same composition (no key() teardown) so the
            // composable under test must actually observe LocalConfiguration.current.
            val base = LocalConfiguration.current
            val configuration = Configuration(base).apply { setLocales(configurationLocales) }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                Text(formatDeviceInfoReadTime(READ_AT))
            }
        }
    }

    private fun switchLanguage(tag: String) {
        compose.runOnIdle { applyLanguage(tag) }
    }

    private fun applyLanguage(tag: String) {
        val locales = LocaleList.forLanguageTags(tag)
        LocaleList.setDefault(locales)
        configurationLocales = locales
    }

    private fun assertTime(expected: String) {
        assertEquals(expected, shownTime())
        compose.onNodeWithText(expected).assertIsDisplayed()
    }

    private fun shownTime(): String =
        compose.onNodeWithText("", substring = true, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsProperties.Text]
            .joinToString("") { it.text }

    private companion object {
        // 6 December 2026, five past eight in the morning UTC; the default time zone is pinned to UTC.
        val READ_AT: Long = ZonedDateTime.of(2026, 12, 6, 8, 5, 0, 0, java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
    }
}
