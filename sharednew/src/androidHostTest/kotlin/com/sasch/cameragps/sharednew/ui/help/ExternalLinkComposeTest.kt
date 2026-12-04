package com.sasch.cameragps.sharednew.ui.help

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.review_link_open_failed
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import kotlin.coroutines.cancellation.CancellationException
import org.jetbrains.compose.resources.stringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * External links end in the page's own [GlassSnackbarHost]: a refused address is said once, a
 * success says nothing, and a cancelled open is passed on instead of being reported.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExternalLinkComposeTest {
    @get:Rule val compose = createComposeRule()

    private enum class Outcome { Opened, Refused, Cancelled }

    /** Stands in for the platform: every request is recorded, then opened, refused or cancelled. */
    private class Platform : UriHandler {
        val requested = mutableListOf<String>()
        var outcome = Outcome.Opened

        override fun openUri(uri: String) {
            requested += uri
            when (outcome) {
                Outcome.Opened -> Unit
                Outcome.Refused -> throw IllegalStateException("no app can take $uri")
                Outcome.Cancelled -> throw CancellationException("the page left")
            }
        }
    }

    private val platform = Platform()

    @Test
    fun externalLinkFailureIsVisibleAndSuccessIsSilent() {
        var open: (String) -> Unit = {}
        var failedText = ""
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides platform) {
                val snackbar = rememberGlassSnackbarHostState()
                val opener = rememberOpenExternalLink(snackbar)
                val text = stringResource(Res.string.review_link_open_failed)
                SideEffect {
                    open = opener
                    failedText = text
                }
                CameraGpsTheme {
                    GlassBackground(contentIsBackdropSource = false) {
                        Box(Modifier.fillMaxSize())
                        GlassSnackbarHost(snackbar)
                    }
                }
            }
        }
        fun tap(address: String) {
            compose.runOnIdle { open(address) }
            compose.mainClock.advanceTimeByFrame()
        }

        // Nothing is opened while the page composes.
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)
        assertEquals(emptyList<String>(), platform.requested)

        // A success opens once and says nothing.
        tap("https://example.com/guide")
        assertEquals(listOf("https://example.com/guide"), platform.requested)
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)

        // A refused address is said once, in the page's own bar, without naming the address.
        platform.outcome = Outcome.Refused
        tap("https://example.com/private?q=secret")
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(1)
        compose.onNodeWithText(failedText).assertIsDisplayed()
        compose.onAllNodes(hasText("private?q=secret", substring = true)).assertCountEquals(0)
        assertEquals(listOf("https://example.com/guide", "https://example.com/private?q=secret"), platform.requested)
        // A second refusal while the bar is up does not stack a second bar, and does not retry.
        tap("https://example.com/other")
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(1)
        assertEquals(3, platform.requested.size)
        compose.mainClock.advanceTimeBy(4_000)
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)

        // A cancelled open is passed on to the caller; it is not a failure and nothing is said.
        platform.outcome = Outcome.Cancelled
        val passed = runCatching { open("https://example.com/leaving") }.exceptionOrNull()
        assertTrue("the cancellation reaches the caller, got $passed", passed is CancellationException)
        compose.mainClock.advanceTimeByFrame()
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(0)
        assertEquals(4, platform.requested.size)
    }
}
