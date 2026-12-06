package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.remote.wifi.PhotoMetadataState
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerZoomComposeTest {
    @get:Rule val compose = createComposeRule()

    private val capture = WifiCameraCapture("a", listOf(
        WifiCameraPhoto(42, "A.JPG", 5_000_000, "image/jpeg", "20260101T120000", captureId = "a"),
    ))

    @Test
    fun theExifBarOpensTheDetailsOnATapNeverOnASwipe() {
        // The portrait layout has no info strip under the photo (v0.15.0); the EXIF bar under the
        // top bar is the details opener. It is a button: a swipe over it does nothing, a tap opens.
        val zoom = ViewerZoomState()
        val drawer = ViewerDrawerState(false)
        val info = viewerInfoStrip(capture, WifiFormatPolicy.Original)
        val parts = ViewerParts(
            title = "A.JPG", capturedAt = null, position = null, selectedCount = 0,
            info = info, capture = capture, image = null,
            metadata = MutableStateFlow<PhotoMetadataState>(PhotoMetadataState.Idle),
            download = null, transfer = WifiImageTransferState(), selected = false, selectEnabled = true,
            onBack = {}, onToggleSelected = {}, onDownload = {}, onCancel = {}, onOpenDetails = { drawer.show() },
        )
        val bitmap = ImageBitmap(400, 400)
        compose.setContent {
            val pager = rememberPagerState { 1 }
            val stripFocus = remember { FocusRequester() }
            CameraGpsTheme(darkTheme = true) {
                GlassBackground {
                    ViewerBody(
                        WindowClass.Portrait, parts, drawer, stripFocus,
                        photo = { modifier ->
                            ViewerPager(pager, listOf(capture), WifiRemoteState(), { bitmap }, { false }, true, zoom, modifier.testTag("photo"))
                        },
                        strip = { modifier -> ViewerInfoStripBar(info, parts.onOpenDetails, modifier.testTag("strip")) },
                        film = { modifier -> Box(modifier) },
                        zoomState = zoom,
                    )
                }
            }
        }
        compose.onNodeWithTag("strip").assertDoesNotExist()
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG).performTouchInput { swipeUp(startY = centerY, endY = centerY - 150f) }
        compose.runOnIdle { assertFalse("a swipe over the EXIF bar opened the drawer", drawer.open) }
        compose.onNodeWithTag(VIEWER_EXIF_HUD_TAG).performClick()
        compose.runOnIdle { assertTrue("a tap on the EXIF bar opens the drawer", drawer.open) }
    }

    @Test
    fun horizontalSwipeOnThePortraitPhotoStillSettlesTheNextPage() {
        val next = WifiCameraCapture("b", listOf(capture.preview.copy(handle = 43, filename = "B.JPG", captureId = "b")))
        val captures = listOf(capture, next)
        val drawer = ViewerDrawerState(false)
        val parts = ViewerParts(
            title = capture.name, capturedAt = null, position = null, selectedCount = 0,
            info = null, capture = capture, image = null,
            metadata = MutableStateFlow(PhotoMetadataState.Idle),
            download = null, transfer = WifiImageTransferState(), selected = false, selectEnabled = false,
            onBack = {}, onToggleSelected = {}, onDownload = {}, onCancel = {}, onOpenDetails = drawer::show,
        )
        val bitmap = ImageBitmap(600, 300)
        lateinit var pager: PagerState
        compose.setContent {
            pager = rememberPagerState { captures.size }
            val zoom = ViewerZoomState()
            val stripFocus = remember { FocusRequester() }
            CameraGpsTheme {
                GlassBackground {
                    ViewerBody(
                        WindowClass.Portrait, parts, drawer, stripFocus,
                        photo = { modifier ->
                            ViewerPager(pager, captures, WifiRemoteState(), { bitmap }, { false }, true, zoom, modifier.testTag("photo"))
                        },
                        strip = {}, film = {}, zoomState = zoom,
                    )
                }
            }
        }
        compose.onNodeWithTag("photo").performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertEquals(1, pager.settledPage)
            assertFalse(drawer.open)
        }
    }

    @Test
    fun accessibilityAndKeyboardUseTheSameBoundedZoom() {
        val zoom = ViewerZoomState()
        val bitmap = ImageBitmap(400, 400)
        compose.setContent {
            val pager = rememberPagerState { 1 }
            CameraGpsTheme {
                ViewerPager(
                    pager, listOf(capture), WifiRemoteState(), { bitmap }, { false }, true, zoom, Modifier.size(300.dp),
                )
            }
        }
        val photo = compose.onNodeWithContentDescription(capture.name)
        fun performAction(label: String) {
            val action = photo.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == label }
            compose.runOnIdle { assertTrue(action.action()) }
            compose.waitForIdle()
        }

        performAction("Zoom in")
        compose.runOnIdle { assertEquals(2.5f, zoom.value.scale) }
        performAction("Pan right")
        compose.runOnIdle { assertTrue(zoom.value.offset.x < 0f) }
        performAction("Reset zoom")
        compose.runOnIdle { assertEquals(ViewerZoom(), zoom.value) }

        photo.requestFocus()
        photo.performKeyInput { pressKey(Key.Equals) }
        compose.runOnIdle { assertEquals(2.5f, zoom.value.scale) }
        photo.performKeyInput { pressKey(Key.DirectionLeft) }
        compose.runOnIdle { assertTrue(zoom.value.offset.x > 0f) }
        photo.performKeyInput { pressKey(Key.Zero) }
        compose.runOnIdle { assertEquals(ViewerZoom(), zoom.value) }
    }

    @Test
    fun previewAspectChangeAndViewportResizeReclampLivePagerOffset() {
        val zoom = ViewerZoomState()
        var bitmap by mutableStateOf(ImageBitmap(400, 400))
        var height by mutableStateOf(300.dp)
        var viewport = Size.Zero
        compose.setContent {
            val pager = rememberPagerState { 1 }
            CameraGpsTheme {
                ViewerPager(
                    pager, listOf(capture), WifiRemoteState(), { bitmap }, { false }, true, zoom,
                    Modifier.size(300.dp, height).onSizeChanged { viewport = Size(it.width.toFloat(), it.height.toFloat()) },
                )
            }
        }
        compose.runOnIdle {
            zoom.value = ViewerZoom(2.5f, Offset(viewport.width * .6f, viewport.height * .6f))
            bitmap = ImageBitmap(400, 100)
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals("wide preview cannot pan vertically", 0f, zoom.value.offset.y, .01f)
            bitmap = ImageBitmap(400, 400)
        }
        compose.waitForIdle()
        compose.runOnIdle {
            zoom.value = ViewerZoom(2.5f, Offset(viewport.width * .6f, viewport.height * .6f))
            height = 100.dp
        }
        compose.waitForIdle()
        compose.runOnIdle {
            val actual = zoom.value
            val expected = viewerZoomTransform(ViewerZoom(2.5f, Offset(viewport.width * .6f, viewport.width * .6f)), 1f, Offset.Zero, Offset.Zero, viewport, Size(400f, 400f))
            assertEquals(expected.scale, actual.scale, .01f)
            assertEquals(expected.offset.x, actual.offset.x, .01f)
            assertEquals(expected.offset.y, actual.offset.y, .01f)
            assertNotEquals("resize must actually clamp the previous offset", viewport.width * .6f, actual.offset.y, .01f)
        }
    }
}
