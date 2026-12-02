package com.sasch.cameragps.sharednew.ui.remote

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.remote.wifi.CatalogSnapshot
import com.sasch.cameragps.sharednew.remote.wifi.ThumbnailStatsSink
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteConnection
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.groupCameraPhotos
import com.sasch.cameragps.sharednew.ui.components.motion.PhotoFlightRect
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.components.motion.fittedImageRect
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoFlightComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(effectContext = durationScale)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val photos = (1L..30).map { handle ->
        WifiCameraPhoto(handle, "PHOTO_$handle.JPG", 200_000, "image/jpeg",
            "20260101T1200${handle.toString().padStart(2, '0')}", captureId = "capture-$handle")
    }
    private val captures = groupCameraPhotos(photos)
    private val first get() = captures[0]
    private val second get() = captures[1]
    private val day get() = controller.sessions.value["CAMERA"]?.wifiRemote?.photoBrowser
    private val flight get() = compose.onNodeWithTag("photo_flight", useUnmergedTree = true)
    private val close get() = compose.onNodeWithContentDescription("Back to camera photos")
    private val grid get() = compose.onNode(hasScrollToIndexAction())
    private var visible by mutableStateOf(true)
    private lateinit var controller: WifiRemoteController
    private lateinit var viewModel: WifiRemoteViewModel

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun openingStartsAtTheGridImageAndLandsOnThePreview() {
        show()
        val source = imageBounds(tile(first.name))
        tile(first.name).performClick()
        frames(1)
        close.assertExists()
        assertEquals(color(first.preview.handle), pixel(source.center))
        val target = imageBounds(tile(first.name))
        val targetPixel = Offset(target.center.x, target.top + target.height / 4)
        assertFalse("The viewer image is hidden while the opening thumbnail flies", pixel(targetPixel) == Color.Red)
        frames(1)
        flight.assertExists()
        assertRect(source, bounds(flight))
        advance(MotionTokens.LongMs / 2)
        val middle = bounds(flight)
        advance(MotionTokens.LongMs / 2)
        flight.assertDoesNotExist()
        assertRect(target, imageBounds(tile(first.name)))
        assertBetween(source, middle, target)
        assertEquals(color(first.preview.handle), pixel(targetPixel))
        back()
        grid.assertExists()
        assertRect(target, bounds(flight))
        assertFalse("The destination tile is hidden until landing", pixel(source.center) == Color.Red)
        // The animation's first tick establishes t=0. Allow the recomposition that removes it.
        frames(1)
        advance(MotionTokens.MediumMs)
        flight.assertDoesNotExist()
        assertEquals(color(first.preview.handle), pixel(source.center))
    }

    @Test
    fun returnUsesTheCurrentPhotoAndSkipsAnOffscreenTile() {
        show()
        val secondTile = imageBounds(tile(second.name))
        clickFirst()
        advance(MotionTokens.LongMs)
        compose.onNodeWithContentDescription("Photo 2 of 30").performClick()
        advance(600)
        assertEquals(second.id, viewModel.viewedCapture()?.id)
        val secondPreview = imageBounds(tile(second.name))
        back()
        grid.assertExists()
        assertRect(secondPreview, bounds(flight))
        advance(MotionTokens.MediumMs / 2)
        assertBetween(secondPreview, bounds(flight), secondTile)
        advance(MotionTokens.MediumMs / 2)
        flight.assertDoesNotExist()
        assertEquals(color(second.preview.handle), pixel(secondTile.center))

        val offscreen = captures.last()
        tile(offscreen.name).assertDoesNotExist()
        commit { viewModel.previewPhoto(offscreen.id) }
        pumpUntil { controller.thumbnails.value.containsKey(offscreen.thumbnail.handle) }
        frames(4)
        close.assertExists()
        back()
        grid.assertExists()
        flight.assertDoesNotExist()
        tile(offscreen.name).assertDoesNotExist()
    }

    @Test
    fun removingMotionPresentsBothRoutesImmediately() {
        show(scale = 0f)
        clickFirst()
        close.assertExists()
        flight.assertDoesNotExist()
        val target = imageBounds(tile(first.name))
        assertEquals(color(first.preview.handle), pixel(Offset(target.center.x, target.top + target.height / 4)))
        back()
        grid.assertExists()
        flight.assertDoesNotExist()
        assertEquals(color(first.preview.handle), pixel(imageBounds(tile(first.name)).center))
    }

    @Test
    fun systemBackDuringAnOpeningCancelsItAndClosesThePreviewOnce() {
        show()
        clickFirst()
        flight.assertExists()
        commit { compose.activity.onBackPressedDispatcher.onBackPressed() }
        close.assertDoesNotExist()
        grid.assertExists()
        flight.assertDoesNotExist()
        assertNull(viewModel.viewedPhotoIndex)
        assertEquals("2026-01-01", day?.dateKey)
        advance(MotionTokens.LongMs)
        flight.assertDoesNotExist()
    }

    @Test
    fun flightIsDecorativeAndDoesNotSwallowThePhotoDoubleTap() {
        show()
        clickFirst()
        val config = flight.fetchSemanticsNode().config
        assertFalse(config.contains(SemanticsActions.OnClick))
        assertFalse(config.contains(SemanticsProperties.Focused))
        advance(MotionTokens.LongMs / 2)
        val photo = tile(first.name)
        val point = bounds(flight).center
        assertTrue(bounds(photo).contains(point))
        val localPoint = point - bounds(photo).topLeft
        photo.performTouchInput { doubleClick(localPoint) }
        advance(MotionTokens.MediumMs / 2)
        flight.assertDoesNotExist()
        val actions = photo.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertTrue(actions.any { it.label == "Reset zoom" })
    }

    @Test
    fun removingMotionOrLosingVisibilityReleasesAnInFlightImage() {
        show()
        clickFirst()
        flight.assertExists()
        commit { durationScale.scaleFactor = 0f }
        flight.assertDoesNotExist()
        close.assertExists()
        back()
        commit { durationScale.scaleFactor = 1f }
        clickFirst()
        flight.assertExists()
        commit { visible = false }
        flight.assertDoesNotExist()
        close.assertExists()
        commit { visible = true }
        flight.assertDoesNotExist()
    }

    private fun show(scale: Float = 1f) {
        durationScale.scaleFactor = scale
        val bitmaps = photos.associate { it.handle to bitmap(color(it.handle)) }
        val catalog = CatalogSnapshot.of(captures)
        val connection = object : WifiRemoteConnection {
            override val cameraName = "Test camera"
            override val canCapture = false
            override val canTransferImages = true
            override val hasLiveViewStream = false
            override val images = emptyFlow<ImageBitmap>()
            override val lost = flow<Unit> { awaitCancellation() }
            override suspend fun capture() = error("unused")
            override suspend fun close() {}
            override suspend fun openCatalog() = catalog.dates
            override suspend fun dayPhotos(dateKey: String) = catalog.day(dateKey)
            override suspend fun photoThumbnail(handle: Long, stats: ThumbnailStatsSink?) = bitmaps[handle]
        }
        controller = WifiRemoteController(scope, CameraSessionRegistry(), { _, _ -> connection }, {}, {})
        viewModel = WifiRemoteViewModel("camera", controller)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = visible, platformScale = scale) {
                CameraGpsTheme {
                    Box(Modifier.fillMaxSize().testTag("flight_root")) {
                        WifiRemoteScreen(viewModel, {}, {}, {}, { true }, {})
                    }
                }
            }
        }
        commit { controller.connect("camera", "127.0.0.1", visit = viewModel.visit) }
        pumpUntil { controller.sessions.value["CAMERA"]?.wifiRemote?.phase == WifiRemotePhase.Ready && day?.dates?.isNotEmpty() == true }
        commit { viewModel.openDate("2026-01-01") }
        pumpUntil { controller.thumbnails.value.containsKey(first.thumbnail.handle) &&
            controller.thumbnails.value.containsKey(second.thumbnail.handle) }
        advance(MotionTokens.LongMs)
        grid.assertExists()
    }

    private fun clickFirst() {
        tile(first.name).performClick()
        frames(2)
    }

    private fun back() {
        close.performClick()
        frames(2)
    }

    private fun tile(name: String) = compose.onNodeWithContentDescription(name)
    private fun bounds(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().boundsInRoot

    private fun imageBounds(node: SemanticsNodeInteraction): Rect {
        val box = bounds(node)
        val fit = fittedImageRect(box.size, 2f)
        return Rect(Offset(box.left + fit.left, box.top + fit.top), Size(fit.width, fit.height))
    }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        frames(2)
    }

    private fun frames(count: Int) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun advance(ms: Int) {
        compose.mainClock.advanceTimeBy(ms.toLong())
        frames(1)
    }

    private fun pumpUntil(condition: () -> Boolean) {
        compose.waitUntil(5_000) {
            frames(1)
            condition()
        }
    }

    private fun pixel(point: Offset): Color {
        val root = compose.onNodeWithTag("flight_root")
        val local = point - bounds(root).topLeft
        val pixels = root.captureToImage().toPixelMap()
        return pixels[local.x.roundToInt(), local.y.roundToInt()]
    }

    private fun assertRect(expected: Rect, actual: Rect) {
        assertEquals("left", expected.left, actual.left, 1f)
        assertEquals("top", expected.top, actual.top, 1f)
        assertEquals("width", expected.width, actual.width, 1f)
        assertEquals("height", expected.height, actual.height, 1f)
    }

    private fun assertBetween(from: Rect, middle: Rect, to: Rect) {
        val edges = listOf(Triple(from.left, middle.left, to.left), Triple(from.top, middle.top, to.top),
            Triple(from.right, middle.right, to.right), Triple(from.bottom, middle.bottom, to.bottom))
        for ((start, point, end) in edges) {
            assertTrue("$point must lie between $start and $end", point in minOf(start, end)..maxOf(start, end))
        }
        assertTrue(middle != from && middle != to)
    }

    private fun color(handle: Long) = if (handle % 2 == 0L) Color.Green else Color.Red

    private fun bitmap(color: Color) = ImageBitmap(40, 20).also { bitmap ->
        Canvas(bitmap).drawRect(0f, 0f, 40f, 20f, Paint().also { it.color = color })
    }
}

class PhotoFlightGeometryTest {
    @Test
    fun fittedRectsCenterPortraitLandscapeAndSquareImages() {
        val box = Size(200f, 100f)
        assertEquals(PhotoFlightRect(0f, 0f, 200f, 100f), fittedImageRect(box, 2f))
        assertEquals(PhotoFlightRect(75f, 0f, 50f, 100f), fittedImageRect(box, 0.5f))
        assertEquals(PhotoFlightRect(50f, 0f, 100f, 100f), fittedImageRect(box, 1f))
        assertEquals(PhotoFlightRect(0f, 0f, 0f, 0f), fittedImageRect(Size.Zero, 2f))
    }

    @Test
    fun layerInterpolationStartsAndEndsAtItsAnchorsAndPreservesAspect() {
        val from = PhotoFlightRect(10f, 30f, 40f, 20f)
        val to = PhotoFlightRect(50f, 100f, 200f, 100f)
        assertEquals(from, from.interpolate(to, 0f))
        assertEquals(to, from.interpolate(to, 1f))
        val midway = from.interpolate(to, 0.5f)
        assertEquals(2f, midway.width / midway.height, 0f)
    }
}
