package com.sasch.cameragps.sharednew.ui.remote

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.ComposeUiTestConfig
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
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.CaptureResult
import com.sasch.cameragps.sharednew.ui.components.motion.DefaultPendingWindowMs
import com.sasch.cameragps.sharednew.ui.components.motion.FallbackMotion
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.ScenePhotoRole
import com.sasch.cameragps.sharednew.ui.components.motion.sceneFallbackMotion
import com.sasch.cameragps.sharednew.ui.components.motion.scenePhotoEndpoint
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.SceneDrawing
import com.sasch.cameragps.sharednew.ui.components.motion.SceneTransitionHost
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
import org.robolectric.shadows.ShadowLog
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoFlightComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(ComposeUiTestConfig(effectContext = durationScale))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val photos = (1L..30).map { handle ->
        WifiCameraPhoto(handle, "PHOTO_$handle.JPG", 200_000, "image/jpeg",
            "20260101T1200${handle.toString().padStart(2, '0')}", captureId = "capture-$handle")
    }
    private val captures = groupCameraPhotos(photos)
    private val first get() = captures[0]
    private val second get() = captures[1]
    private val day get() = controller.sessions.value["CAMERA"]?.wifiRemote?.photoBrowser
    private lateinit var sceneHost: SceneTransitionHost

    private fun flightRect(): Rect = compose.runOnIdle {
        val active = checkNotNull(sceneHost.active.value)
        (active.drawing as SceneDrawing.Photo).rectAt(active.progress.value)
    }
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
        assertRect(source, flightRect())
        advance(MotionTokens.LongMs / 2)
        val middle = flightRect()
        advance(MotionTokens.LongMs / 2)
        assertNull(compose.runOnIdle { sceneHost.active.value })
        assertRect(target, imageBounds(tile(first.name)))
        assertBetween(source, middle, target)
        assertEquals(color(first.preview.handle), pixel(targetPixel))
        back()
        grid.assertExists()
        assertRect(target, compose.runOnIdle { checkNotNull(sceneHost.active.value).from })
        assertFalse("The destination tile is hidden until landing", pixel(source.center) == Color.Red)
        // The animation's first tick establishes t=0. Allow the recomposition that removes it.
        frames(1)
        advance(MotionTokens.MediumMs)
        assertNull(compose.runOnIdle { sceneHost.active.value })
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
        assertRect(secondPreview, compose.runOnIdle { checkNotNull(sceneHost.active.value).from })
        advance(MotionTokens.MediumMs / 2)
        assertBetween(secondPreview, flightRect(), secondTile)
        advance(MotionTokens.MediumMs / 2)
        assertNull(compose.runOnIdle { sceneHost.active.value })
        assertEquals(color(second.preview.handle), pixel(secondTile.center))

        val offscreen = captures.last()
        tile(offscreen.name).assertDoesNotExist()
        commit { viewModel.previewPhoto(offscreen.id) }
        pumpUntil { controller.thumbnails.value.containsKey(offscreen.thumbnail.handle) }
        frames(4)
        close.assertExists()
        back()
        grid.assertExists()
        assertNull(compose.runOnIdle { sceneHost.active.value })
        tile(offscreen.name).assertDoesNotExist()
    }

    @Test
    fun removingMotionPresentsBothRoutesImmediately() {
        show(scale = 0f)
        clickFirst()
        close.assertExists()
        assertNull(compose.runOnIdle { sceneHost.active.value })
        val target = imageBounds(tile(first.name))
        assertEquals(color(first.preview.handle), pixel(Offset(target.center.x, target.top + target.height / 4)))
        back()
        grid.assertExists()
        assertNull(compose.runOnIdle { sceneHost.active.value })
        assertEquals(color(first.preview.handle), pixel(imageBounds(tile(first.name)).center))
    }

    @Test
    fun systemBackDuringAnOpeningReversesItAndClosesThePreviewOnce() {
        show()
        clickFirst()
        assertTrue(compose.runOnIdle { sceneHost.active.value != null })
        advance(MotionTokens.LongMs / 3)
        val interrupted = flightRect()
        commit { compose.activity.onBackPressedDispatcher.onBackPressed() }
        close.assertDoesNotExist()
        grid.assertExists()
        val reverse = compose.runOnIdle { checkNotNull(sceneHost.active.value) }
        assertTrue(reverse.returning)
        assertRect(interrupted, reverse.from)
        assertEquals(color(first.preview.handle), pixel(flightRect().center))
        assertNull(viewModel.viewedPhotoIndex)
        assertEquals("2026-01-01", day?.dateKey)
        advance(MotionTokens.LongMs)
        assertNull(compose.runOnIdle { sceneHost.active.value })
    }

    @Test
    fun flightIsDecorativeAndDoesNotSwallowThePhotoDoubleTap() {
        show()
        clickFirst()
        compose.onNodeWithTag("photo_flight", useUnmergedTree = true).assertDoesNotExist()
        advance(MotionTokens.LongMs / 2)
        val photo = tile(first.name)
        val point = flightRect().center
        assertTrue(bounds(photo).contains(point))
        val localPoint = point - bounds(photo).topLeft
        photo.performTouchInput { doubleClick(localPoint) }
        advance(MotionTokens.MediumMs / 2)
        assertNull(compose.runOnIdle { sceneHost.active.value })
        val actions = photo.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertTrue(actions.any { it.label == "Reset zoom" })
    }

    @Test
    fun removingMotionOrLosingVisibilityReleasesAnInFlightImage() {
        show()
        clickFirst()
        assertTrue(compose.runOnIdle { sceneHost.active.value != null })
        commit { durationScale.scaleFactor = 0f }
        assertNull(compose.runOnIdle { sceneHost.active.value })
        close.assertExists()
        back()
        commit { durationScale.scaleFactor = 1f }
        clickFirst()
        assertTrue(compose.runOnIdle { sceneHost.active.value != null })
        commit { visible = false }
        assertNull(compose.runOnIdle { sceneHost.active.value })
        close.assertExists()
        commit { visible = true }
        assertNull(compose.runOnIdle { sceneHost.active.value })
    }

    @Test
    fun delayedPhotoHoldsTheViewerBodyAndAspectMismatchFadesFromTheHeldFrame() {
        val scene = showEndpoints()
        open(scene)
        advance(64)
        assertTrue(compose.runOnIdle { sceneHost.pending.value != null })
        val chrome = Offset(270f, 310f)
        val photo = Offset(200f, 240f)
        val hiddenChrome = pixel(chrome)
        val hiddenPhoto = pixel(photo)
        assertFalse(hiddenChrome == Color.Magenta)
        commit { scene.target = bitmap(Color.Green, width = 20) }
        val fallback = compose.runOnIdle { checkNotNull(sceneHost.fallback.value) }
        assertEquals(FallbackMotion.Fade, fallback.motion)
        assertTrue(fallback.reason.contains("aspect ratio"))
        assertNull(compose.runOnIdle { sceneHost.active.value })
        assertFalse(pixel(chrome) == Color.Magenta)
        assertFalse(pixel(photo) == Color.Green)
        advance(MotionTokens.MediumMs / 2)
        val fading = pixel(chrome)
        assertFalse(fading == hiddenChrome)
        assertFalse(fading == Color.Magenta)
        advance(MotionTokens.MediumMs)
        assertEquals(Color.Magenta, pixel(chrome))
        assertEquals(Color.Green, pixel(photo))
        assertFalse(hiddenPhoto == pixel(photo))
    }

    @Test
    fun activePhotoRedirectsAfterLayoutAndAfterTheTargetIsRecreated() {
        val scene = showEndpoints()
        commit { scene.target = bitmap(Color.Green) }
        open(scene)
        advance(48)
        val flight = compose.runOnIdle { checkNotNull(sceneHost.active.value) }
        val previous = flightRect()
        commit {
            scene.width = 320
            scene.targetX = 115
        }
        assertTrue(compose.runOnIdle { sceneHost.active.value === flight })
        assertEquals(115f, flight.to.left, 1f)
        assertBetween(previous, flightRect(), flight.to)

        commit { scene.target = null }
        val held = flightRect()
        advance(80)
        assertRect(held, flightRect())
        commit {
            scene.targetX = 165
            scene.target = bitmap(Color.Green)
        }
        assertTrue(compose.runOnIdle { sceneHost.active.value === flight })
        assertEquals(165f, flight.to.left, 1f)
        assertEquals(Color.Red, pixel(flightRect().center))
        advance(MotionTokens.LongMs)
        assertNull(compose.runOnIdle { sceneHost.active.value })
        assertEquals(Color.Green, pixel(flight.to.center))
    }

    @Test
    fun missingActiveTargetLandsAtOnceWithoutFadingTheViewerAgain() {
        val scene = showEndpoints()
        commit { scene.target = bitmap(Color.Green) }
        open(scene)
        advance(48)
        assertTrue(compose.runOnIdle { sceneHost.active.value != null })
        // The flight is on screen, so the destination around it is already visible.
        val chrome = Offset(270f, 310f)
        assertEquals(Color.Magenta, pixel(chrome))
        commit { scene.target = null }
        advance(120)
        assertTrue(compose.runOnIdle { sceneHost.active.value != null })
        advance(96)
        assertNull(compose.runOnIdle { sceneHost.active.value })
        assertEquals(Color.Magenta, pixel(chrome))
        advance(MotionTokens.MediumMs / 2)
        assertEquals(Color.Magenta, pixel(chrome))
        val line = ShadowLog.getLogsForTag("AlphaScene").single { it.msg.startsWith("phase=fallback ") }.msg
        assertTrue(line.contains("motion=Fade"))
        assertTrue(line.contains("afterTakeoff=true"))
        assertTrue(line.endsWith("reason=photo target did not return within $DefaultPendingWindowMs ms"))
        // The reported wait is the time in flight, not the pending window that preceded it.
        val waitedMs = Regex("waitedMs=(\\d+)").find(line)!!.groupValues[1].toLong()
        assertTrue(waitedMs >= DefaultPendingWindowMs)
    }

    @Test
    fun aspectMismatchAfterTakeoffSwapsThePhotoWithoutFadingTheViewerAgain() {
        val scene = showEndpoints()
        commit { scene.target = bitmap(Color.Green) }
        open(scene)
        advance(48)
        assertTrue(compose.runOnIdle { sceneHost.active.value != null })
        val chrome = Offset(270f, 310f)
        assertEquals(Color.Magenta, pixel(chrome))
        commit { scene.target = bitmap(Color.Green, width = 20) }
        assertNull(compose.runOnIdle { sceneHost.active.value })
        assertEquals(Color.Magenta, pixel(chrome))
        assertEquals(Color.Green, pixel(Offset(200f, 240f)))
        assertTrue(ShadowLog.getLogsForTag("AlphaScene").any {
            it.msg.startsWith("phase=fallback ") && it.msg.contains("afterTakeoff=true") &&
                it.msg.endsWith("reason=photo aspect ratio mismatch")
        })
    }

    @Test
    fun aRedirectAtTheEndOfTheCurveKeepsTheLastRect() {
        val from = Rect(0f, 0f, 40f, 20f)
        val first = Rect(100f, 100f, 140f, 120f)
        val moved = Rect(200f, 200f, 240f, 220f)
        val drawing = SceneDrawing.Photo(bitmap(Color.Red), from, first)
        val same = { expected: Rect, actual: Rect ->
            assertEquals(expected.left, actual.left, 0f)
            assertEquals(expected.top, actual.top, 0f)
            assertEquals(expected.right, actual.right, 0f)
            assertEquals(expected.bottom, actual.bottom, 0f)
        }
        same(first, drawing.rectAt(1f))
        // Nothing is left to interpolate from, so a move that late is not started at all. A
        // segment started at 1f used to divide by zero on the next draw.
        drawing.redirect(moved, 1f)
        same(first, drawing.rectAt(1f))
        same(first, drawing.destination)
        // Halfway between `from` and `first`: where the proxy is when the target moves.
        val shown = Rect(50f, 50f, 90f, 70f)
        val midway = SceneDrawing.Photo(bitmap(Color.Red), from, first)
        same(shown, midway.rectAt(0.5f))
        midway.redirect(moved, 0.5f)
        same(shown, midway.rectAt(0.5f))
        same(moved, midway.rectAt(1f))
    }

    @Test
    fun returnUsesRegularAndModalOverlayRetiresTheProxy() {
        val scene = showEndpoints()
        commit { scene.target = bitmap(Color.Green) }
        open(scene)
        advance(MotionTokens.LongMs)
        commit {
            assertTrue(sceneHost.capturePhoto(scene.key, returning = true) is CaptureResult.Captured)
            scene.viewer = false
        }
        val returning = compose.runOnIdle { checkNotNull(sceneHost.active.value) }
        // From this tick on, time advances in complete frames on the same host timeline.
        val start = compose.runOnIdle { returning.progress.value }
        assertTrue(start == 0f || start == MotionTokens.Regular.transform(16f / MotionTokens.MediumMs))
        val offset = if (start == 0f) 0 else 16
        frames(6)
        val expected = MotionTokens.Regular.transform((96f + offset) / MotionTokens.MediumMs)
        assertEquals(expected, compose.runOnIdle { returning.progress.value }, 0.005f)
        assertTrue(pixel(Offset(60f, 70f)) != Color.Red)
        commit { scene.modal = true }
        assertNull(compose.runOnIdle { sceneHost.active.value })
        assertNull(compose.runOnIdle { sceneHost.fallback.value })
    }

    @Test
    fun disabledGridEndpointCannotCaptureEvenWithAVisibleImage() {
        val scene = showEndpoints()
        assertEquals(Color.Red, pixel(Offset(60f, 70f)))
        // This is the same source gate a visible tile uses while the grid is scrolling.
        commit { scene.gridEnabled = false }
        assertTrue(compose.runOnIdle { sceneHost.capturePhoto(scene.key) is CaptureResult.NotCaptured })
        assertNull(compose.runOnIdle { sceneHost.pending.value })
    }

    private class Endpoints {
        val key = SceneKey.Photo("test-photo")
        var viewer by mutableStateOf(false)
        var target by mutableStateOf<ImageBitmap?>(null)
        var gridEnabled by mutableStateOf(true)
        var width by mutableStateOf(360)
        var targetX by mutableStateOf(150)
        var modal by mutableStateOf(false)
    }

    private fun showEndpoints(): Endpoints {
        val scene = Endpoints()
        val source = bitmap(Color.Red)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme {
                    GlassBackground(Modifier.width(scene.width.dp).testTag("flight_root"), contentIsBackdropSource = false) {
                        sceneHost = checkNotNull(LocalSceneTransitionHost.current)
                        if (scene.viewer) {
                            Box(Modifier.fillMaxSize().sceneFallbackMotion(scene.key, returning = false)) {
                                Box(Modifier.offset(260.dp, 300.dp).size(20.dp).background(Color.Magenta))
                                scene.target?.let { image ->
                                    FittedThumbnail(image, Modifier.offset(scene.targetX.dp, 190.dp).size(100.dp)
                                        .scenePhotoEndpoint(scene.key, image, source, ScenePhotoRole.Viewer))
                                }
                            }
                        } else {
                            FittedThumbnail(source, Modifier.offset(20.dp, 30.dp).size(80.dp)
                                .sceneFallbackMotion(scene.key, returning = true)
                                .scenePhotoEndpoint(scene.key, source, source, ScenePhotoRole.Grid) { scene.gridEnabled })
                        }
                        if (scene.modal) CapsuleDialog(
                            onDismissRequest = {}, title = "Modal", message = null,
                            confirm = null, dismiss = null,
                        )
                    }
                }
            }
        }
        frames(2)
        return scene
    }

    private fun open(scene: Endpoints) = commit {
        assertTrue(sceneHost.capturePhoto(scene.key) is CaptureResult.Captured)
        scene.viewer = true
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
                        GlassBackground {
                            sceneHost = checkNotNull(LocalSceneTransitionHost.current)
                            WifiRemoteScreen(viewModel, {}, {}, {}, { true }, {})
                        }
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

    private fun bitmap(color: Color, width: Int = 40) = ImageBitmap(width, 20).also { bitmap ->
        Canvas(bitmap).drawRect(0f, 0f, width.toFloat(), 20f, Paint().also { it.color = color })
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
        // Counted by hand: every edge travels a quarter, a half, three quarters of its own way.
        // Left +40, top +70, width +160, height +80 — so the centre moves (30, 40) -> (90, 95) ->
        // (150, 150) and the 2:1 aspect holds at each stop.
        assertEquals(PhotoFlightRect(20f, 47.5f, 80f, 40f), from.interpolate(to, 0.25f))
        assertEquals(PhotoFlightRect(30f, 65f, 120f, 60f), midway)
        assertEquals(PhotoFlightRect(40f, 82.5f, 160f, 80f), from.interpolate(to, 0.75f))
    }
}
