package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.remote.wifi.CatalogSnapshot
import com.sasch.cameragps.sharednew.remote.wifi.PhotoExif
import com.sasch.cameragps.sharednew.remote.wifi.PhotoMetadataState
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiDownloadFormatSetting
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteConnection
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.groupCameraPhotos
import com.sasch.cameragps.sharednew.remote.wifi.toBasicMetadata
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assert.assertEquals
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
class ViewerMotionComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private val capture = WifiCameraCapture(
        "a", listOf(WifiCameraPhoto(42, "A.JPG", 5_000_000, "image/jpeg", "", captureId = "a")),
    )
    private val second = WifiCameraCapture(
        "b", listOf(capture.preview.copy(handle = 43, filename = "B.JPG", captureId = "b")),
    )

    @Test
    fun decodedPreviewBlendsInTheSameFitArea() {
        val sharper = solidBitmap(48, Color.Blue)
        var preview by mutableStateOf<ImageBitmap?>(null)
        showPhoto { preview }
        val fitBounds = bounds("photo")
        assertEquals(Color.Red, centerPixel())

        commit { preview = sharper }
        assertEquals(Color.Red, centerPixel())
        assertEquals(fitBounds, bounds("photo"))
        compose.mainClock.advanceTimeBy(96)
        val mix = centerPixel()
        assertTrue("thumbnail and preview both visible: $mix", mix.red > 0f && mix.blue > 0f && mix.blue < 1f)
        compose.mainClock.advanceTimeBy(200 - 96L)
        assertEquals(Color.Blue, centerPixel())
        assertEquals(fitBounds, bounds("photo"))
    }

    @Test
    fun removingMotionWhilePreviewBlendsShowsTheDecodedPhotoOnTheNextFrame() {
        val sharper = solidBitmap(48, Color.Blue)
        var preview by mutableStateOf<ImageBitmap?>(null)
        showPhoto { preview }
        commit { preview = sharper }
        compose.mainClock.advanceTimeBy(64)
        val mix = centerPixel()
        assertTrue("preview blending before removal: $mix", mix.blue > 0f && mix.blue < 1f)

        commit { durationScale.scaleFactor = 0f }
        assertEquals(Color.Blue, centerPixel())
    }

    @Test
    fun cachedPreviewAndPreviewWithAnimationsRemovedAppearOnTheFirstFrame() {
        val sharper = solidBitmap(48, Color.Blue)
        var preview by mutableStateOf<ImageBitmap?>(sharper)
        showPhoto { preview }
        assertEquals(Color.Blue, centerPixel())

        commit { preview = null }
        assertEquals(Color.Red, centerPixel())
        commit {
            durationScale.scaleFactor = 0f
            preview = sharper
        }
        assertEquals(Color.Blue, centerPixel())
    }

    @Test
    fun programmaticZoomUsesMediumPaceAndPagerOnlyObservesTheBaseBoundary() {
        val zoom = ViewerZoomState()
        val bitmap = solidBitmap(48, Color.Red)
        val captures = listOf(capture, second)
        var pagerCompositions = 0
        val probe: (String) -> Unit = { if (it == "pager") pagerCompositions++ }
        lateinit var pager: PagerState
        render {
            pager = rememberPagerState { captures.size }
            CompositionLocalProvider(LocalViewerCompositionProbe provides probe) {
                ViewerPager(
                    pager, captures, WifiRemoteState(), { bitmap }, { false }, true, zoom,
                    Modifier.size(240.dp).testTag("photo"),
                )
            }
        }
        val initialCompositions = compose.runOnIdle { pagerCompositions }

        invokeZoomAction("Zoom in")
        frame()
        assertEquals(ViewerZoom(), zoom.value)
        compose.mainClock.advanceTimeBy(32)
        val zoomedCompositions = compose.runOnIdle { pagerCompositions }
        assertEquals(initialCompositions + 1, zoomedCompositions)
        compose.mainClock.advanceTimeBy(64)
        assertTrue(zoom.value.scale > 1f && zoom.value.scale < 2.5f)
        // The last frame before 200 ms has not reached the endpoint.
        compose.mainClock.advanceTimeBy(96)
        assertTrue(zoom.value.scale < 2.5f)
        frame()
        assertEquals(2.5f, zoom.value.scale)
        assertEquals(zoomedCompositions, compose.runOnIdle { pagerCompositions })

        compose.onNodeWithTag("photo").performTouchInput { swipeLeft() }
        compose.mainClock.advanceTimeBy(300)
        assertEquals(0, pager.settledPage)
        invokeZoomAction("Reset zoom")
        frame()
        assertEquals(2.5f, zoom.value.scale)
        compose.mainClock.advanceTimeBy(96)
        assertTrue(zoom.value.scale > 1f && zoom.value.scale < 2.5f)
        assertEquals(zoomedCompositions, compose.runOnIdle { pagerCompositions })
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs - 96L)
        assertEquals(ViewerZoom(), zoom.value)
        compose.onNodeWithTag("photo").performTouchInput { swipeLeft() }
        compose.mainClock.advanceTimeBy(600)
        assertEquals(1, pager.settledPage)
    }

    @Test
    fun filmstripClaimsItsFinalSlotOnEntryAndReleasesItOnTheFirstFrame() {
        var captures by mutableStateOf(listOf(capture))
        render {
            val stripList = rememberLazyListState()
            ViewerBody(
                WindowClass.NearSquare, parts(), remember { ViewerDrawerState(false) },
                remember { FocusRequester() },
                photo = { Box(it.fillMaxSize().testTag("photo")) }, strip = {},
                film = { modifier ->
                    ViewerFilmstrip(
                        captures, emptyMap(), 0, true, stripList, {},
                        modifier.testTag("filmstrip"),
                    )
                },
            )
        }
        val actionBounds = bounds(VIEWER_ACTION_ROW_TAG)
        compose.onNodeWithTag("filmstrip").assertDoesNotExist()
        val singlePhoto = bounds("photo")
        commit { captures = listOf(capture, second) }
        val stripBounds = bounds("filmstrip")
        val photoWithStrip = bounds("photo")
        assertTrue(photoWithStrip.height < singlePhoto.height)
        assertEquals(actionBounds, bounds(VIEWER_ACTION_ROW_TAG))
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        assertEquals(stripBounds, bounds("filmstrip"))
        assertEquals(photoWithStrip, bounds("photo"))

        commit { captures = listOf(capture) }
        compose.onNodeWithTag("filmstrip").assertDoesNotExist()
        assertEquals(singlePhoto, bounds("photo"))
        assertEquals(actionBounds, bounds(VIEWER_ACTION_ROW_TAG))
    }

    @Test
    fun exifValueIsReadableOnArrivalAndItsTextSettlesOverTheShortPace() {
        val basic = capture.preview.toBasicMetadata()
        val metadata = MutableStateFlow<PhotoMetadataState>(PhotoMetadataState.Loading(basic.handle, basic))
        render {
            ViewerBody(
                WindowClass.NearSquare, parts(metadata), remember { ViewerDrawerState(false) },
                remember { FocusRequester() }, photo = {}, strip = {}, film = {},
            )
        }
        val live = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        compose.onAllNodes(live).assertCountEquals(1)

        compose.runOnIdle {
            metadata.value = PhotoMetadataState.Ready(basic.copy(
                exif = PhotoExif(cameraModel = "Camera Body"),
                extendedRead = true,
            ))
        }
        frame()
        val value = compose.onNodeWithText("Camera Body", useUnmergedTree = true)
        val initialY = value.fetchSemanticsNode().boundsInRoot.top
        compose.mainClock.advanceTimeBy(64)
        val midY = value.fetchSemanticsNode().boundsInRoot.top
        compose.mainClock.advanceTimeBy(MotionTokens.ShortMs - 64L)
        val finalY = value.fetchSemanticsNode().boundsInRoot.top
        assertTrue("text moves up from $initialY through $midY to $finalY", initialY > midY && midY > finalY)
        assertEquals(with(compose.density) { MotionTokens.TextShift.toPx() }, initialY - finalY, 0.5f)
    }

    @Test
    fun downloadPhaseChangesOnlyExposeTheCurrentActionDuringTheCrossfade() {
        var transfer by mutableStateOf(WifiImageTransferState())
        var cancels = 0
        render {
            ViewerBody(
                WindowClass.Portrait, parts(transfer = transfer, onCancel = { cancels++ }),
                remember { ViewerDrawerState(false) }, remember { FocusRequester() },
                photo = {}, strip = {}, film = {},
            )
        }
        val row = compose.onNodeWithTag(VIEWER_ACTION_ROW_TAG)
        val before = bounds(VIEWER_ACTION_ROW_TAG)
        val oldDrawing = row.captureToImage().asAndroidBitmap()
        compose.onNodeWithText("Download").assertIsEnabled()
        commit {
            transfer = WifiImageTransferState(
                WifiImageTransferStatus.Downloading, filename = capture.preview.filename, bytesReceived = 2L, totalBytes = 10L,
            )
        }
        compose.onNodeWithText("Download", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Cancel").assertIsEnabled()
        assertEquals(before, bounds(VIEWER_ACTION_ROW_TAG))
        assertTrue("outgoing drawing covers the slot at t=0", oldDrawing.sameAs(row.captureToImage().asAndroidBitmap()))
        compose.mainClock.advanceTimeBy(64)
        compose.onNodeWithText("Download", useUnmergedTree = true).assertDoesNotExist()
        assertTrue("current drawing is entering", !oldDrawing.sameAs(row.captureToImage().asAndroidBitmap()))
        compose.onNodeWithContentDescription("Cancel").performClick()
        assertEquals(1, compose.runOnIdle { cancels })
    }

    @Test
    fun drawerConstantsMatchTheTallPanelTokens() {
        assertEquals(MotionTokens.LongMs, VIEWER_DETAILS_ENTER_MILLIS)
        assertEquals(MotionTokens.MediumMs, VIEWER_DETAILS_EXIT_MILLIS)
    }

    @Test
    fun filmstripFollowAndThumbnailTapFollowTheMotionPolicy() {
        val photos = (1L..40L).map { handle ->
            WifiCameraPhoto(
                handle, "P$handle.JPG", 5_000_000, "image/jpeg", "20240502T10%02d00".format(handle),
                captureId = "c$handle",
            )
        }
        val days = CatalogSnapshot.of(groupCameraPhotos(photos))
        val connection = object : WifiRemoteConnection {
            override val cameraName = "Test camera"
            override val canCapture = false
            override val canTransferImages = true
            override val hasLiveViewStream = false
            override suspend fun openCatalog() = days.dates
            override suspend fun dayPhotos(dateKey: String) = days.day(dateKey)
            override suspend fun photoPreview(handle: Long): ImageBitmap? = null
            override val images: Flow<ImageBitmap> = emptyFlow()
            override val lost: Flow<Unit> = flow { awaitCancellation() }
            override suspend fun capture() = error("unused")
            override suspend fun close() {}
        }
        val controller = WifiRemoteController(scope, CameraSessionRegistry(), { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        fun browser() = controller.sessions.value["CAMERA"]?.wifiRemote
        compose.waitUntil(5_000) { browser()?.phase == WifiRemotePhase.Ready }
        controller.browseDates("camera")
        compose.waitUntil(5_000) { browser()?.photoBrowser?.dates?.isNotEmpty() == true }
        controller.browseDate("camera", "2024-05-02")
        compose.waitUntil(5_000) { browser()?.photoBrowser?.photos?.isNotEmpty() == true }
        compose.runOnIdle { model.previewPhoto("c1") }
        render {
            val sessions by controller.sessions.collectAsState()
            val state = sessions["CAMERA"]?.wifiRemote ?: WifiRemoteState()
            WifiPhotoViewer(state, model, onDownload = {}, downloadFormat = WifiDownloadFormatSetting.JpgRaw)
        }
        compose.mainClock.advanceTimeBy(600)
        // The strip reports the photo it starts with as a fraction; the viewer remembers the page
        // the pager has settled on.
        // The pager answers ScrollToIndex for the same photos; the filmstrip is the flat
        // row of thumbnails under the photo.
        val strip = compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                SemanticsMatcher("the filmstrip row") { node ->
                    node.config.contains(SemanticsProperties.CollectionInfo) &&
                        node.config[SemanticsProperties.CollectionInfo].columnCount == photos.size &&
                        node.size.height < node.size.width / 4
                },
        )
        fun shown() = model.viewedPhotoIndex
        /** Frames until the viewer reports [page]; it must not need the whole clock. */
        fun awaitPage(page: Int, what: String): Int {
            var frames = 0
            while (shown() != page && frames < 240) {
                frame()
                frames++
            }
            assertTrue("$what came into view (frames=$frames)", frames < 240)
            return frames
        }
        /** Left edge of a thumbnail: 12 dp from the strip's start right after a scroll to it. */
        fun leftOf(label: String): Float =
            compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot.left

        /** The thumbnail's edge after [frames]: without motion the strip is at rest by then. */
        fun leftAfter(label: String, frames: Int): Float {
            repeat(frames) { frame() }
            return leftOf(label)
        }

        /** No glide left: the thumbnail holds still and stays on the strip. */
        fun assertAtRest(label: String, what: String) {
            val first = leftAfter(label, 3)
            val later = leftAfter(label, 12)
            assertTrue("$what holds still ($first -> $later)", abs(first - later) < 0.5f)
            assertTrue("$what is on the strip ($later)", later in 0f..363f)
        }

        // Motion on: a tap pages through an animation. (The follow only moves for a photo that
        // reached an edge of the strip, so the strip starts scrolled on and its first thumbnail is
        // tapped.)
        strip.performScrollToIndex(10)
        assertEquals(12f, leftOf("Photo 11 of 40"), 0.5f)
        compose.onNodeWithContentDescription("Photo 11 of 40").performClick()
        frame()
        assertTrue("pager animating: page ${shown()}", shown() == 0)
        val paging = awaitPage(10, "the eleventh photo")
        assertTrue("the pager takes its time while motion is on (frames=$paging)", paging > 2)
        frame()
        assertTrue(
            "the photo is on the strip: ${leftOf("Photo 11 of 40")}",
            leftOf("Photo 11 of 40") in 0f..363f,
        )

        // The user scrolled the strip away: the follow only reacts to a new photo, it never pulls a
        // freely scrolled strip back.
        strip.performScrollToIndex(20)
        repeat(4) { frame() }
        assertEquals(12f, leftOf("Photo 21 of 40"), 0.5f)

        // Motion removed while the pager is still moving: the strip's follow, started again without
        // motion, steps at once instead of gliding (it only moves while the photo is off the strip's
        // interior, so its resting place is wherever the photo came into view).
        compose.onNodeWithContentDescription("Photo 21 of 40").performClick()
        frame()
        assertTrue("pager animating again: page ${shown()}", shown() == 10)
        commit { durationScale.scaleFactor = 0f }
        awaitPage(20, "the twenty-first photo")
        assertAtRest("Photo 21 of 40", "the strip without motion")

        // Motion removed from the start: a tap lands within a frame or two, and the strip with it.
        compose.onNodeWithContentDescription("Photo 19 of 40").performClick()
        val landing = awaitPage(18, "the nineteenth photo")
        assertTrue("the tap lands at once (frames=$landing)", landing <= 2)
        assertAtRest("Photo 19 of 40", "the strip from the start")
        compose.runOnIdle { assertEquals(18, model.viewedPhotoIndex) }
    }

    private fun render(content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(darkTheme = true) { GlassBackground { content() } }
            }
        }
        compose.mainClock.advanceTimeBy(48)
    }

    private fun showPhoto(preview: () -> ImageBitmap?) {
        val thumbnail = solidBitmap(24, Color.Red)
        val captures = listOf(capture)
        render {
            ViewerPager(
                rememberPagerState { captures.size }, captures, WifiRemoteState(),
                { preview() }, { false }, true, remember { ViewerZoomState() },
                Modifier.size(240.dp).testTag("photo"),
                thumbnailImage = { thumbnail },
            )
        }
    }

    private fun parts(
        metadata: MutableStateFlow<PhotoMetadataState> = MutableStateFlow(PhotoMetadataState.Idle),
        transfer: WifiImageTransferState = WifiImageTransferState(),
        onCancel: () -> Unit = {},
    ) = ViewerParts(
        title = capture.name, capturedAt = null, position = null, selectedCount = 0, info = null,
        capture = capture, image = null, metadata = metadata,
        download = viewerDownloadState(capture, WifiFormatPolicy.Original, emptySet(), transfer, false),
        transfer = transfer, selected = false, selectEnabled = true, onBack = {},
        onToggleSelected = {}, onDownload = {}, onCancel = onCancel, onOpenDetails = null,
    )

    private fun invokeZoomAction(label: String) {
        val node = compose.onNodeWithContentDescription(capture.name).fetchSemanticsNode()
        val action = node.config[SemanticsActions.CustomActions].single { it.label == label }
        compose.runOnIdle { assertTrue(action.action()) }
    }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        frame()
    }

    private fun frame() = compose.mainClock.advanceTimeByFrame()

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun centerPixel(): Color {
        val pixels = compose.onNodeWithTag("photo").captureToImage().toPixelMap()
        return pixels[pixels.width / 2, pixels.height / 2]
    }

    private fun solidBitmap(size: Int, color: Color) = ImageBitmap(size, size).also {
        Canvas(it).drawRect(Rect(0f, 0f, size.toFloat(), size.toFloat()), Paint().apply { this.color = color })
    }
}
