package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferStatus
import com.sasch.cameragps.sharednew.remote.wifi.PhotoExif
import com.sasch.cameragps.sharednew.remote.wifi.PhotoFormat
import com.sasch.cameragps.sharednew.remote.wifi.PhotoMetadata
import com.sasch.cameragps.sharednew.remote.wifi.PhotoMetadataState
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraCapture
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import com.sasch.cameragps.sharednew.remote.wifi.WifiDownloadPlan
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatChoice
import com.sasch.cameragps.sharednew.remote.wifi.WifiFormatPolicy
import com.sasch.cameragps.sharednew.remote.wifi.WifiImageTransferState
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoDownload
import com.sasch.cameragps.sharednew.remote.wifi.WifiSkipReason
import com.sasch.cameragps.sharednew.remote.wifi.captureDownloadSize
import com.sasch.cameragps.sharednew.remote.wifi.formatByteSize
import com.sasch.cameragps.sharednew.remote.wifi.isMissingFormat
import com.sasch.cameragps.sharednew.remote.wifi.planDownloads
import com.sasch.cameragps.sharednew.remote.wifi.singleFormatChoices
import com.sasch.cameragps.sharednew.ui.components.motion.fittedImageRect
import com.sasch.cameragps.sharednew.ui.theme.AlphaColors

internal data class ViewerZoom(val scale: Float = 1f, val offset: Offset = Offset.Zero)

/** Transform the fitted image around the gesture centroid and constrain it to the viewport. */
internal fun viewerZoomTransform(
    current: ViewerZoom, zoom: Float, pan: Offset, centroid: Offset, viewport: Size, image: Size,
): ViewerZoom {
    if (!current.scale.isFinite() || current.scale <= 0f || !zoom.isFinite() ||
        !current.offset.x.isFinite() || !current.offset.y.isFinite() ||
        !pan.x.isFinite() || !pan.y.isFinite() || !centroid.x.isFinite() || !centroid.y.isFinite() ||
        !viewport.width.isFinite() || !viewport.height.isFinite() || !image.width.isFinite() || !image.height.isFinite()
    ) return ViewerZoom()
    val scale = (current.scale * zoom).coerceIn(1f, 4f)
    if (scale <= 1f || viewport.width <= 0f || viewport.height <= 0f || image.width <= 0f || image.height <= 0f) return ViewerZoom()
    val fit = fittedImageRect(viewport, image.width / image.height)
    val limitX = ((fit.width * scale - viewport.width) / 2f).coerceAtLeast(0f)
    val limitY = ((fit.height * scale - viewport.height) / 2f).coerceAtLeast(0f)
    val ratio = scale / current.scale
    val center = Offset(viewport.width / 2f, viewport.height / 2f)
    val offset = current.offset + pan + (centroid - center - current.offset) * (1f - ratio)
    if (!limitX.isFinite() || !limitY.isFinite() || !offset.x.isFinite() || !offset.y.isFinite()) return ViewerZoom()
    return ViewerZoom(scale, Offset(offset.x.coerceIn(-limitX, limitX), offset.y.coerceIn(-limitY, limitY)))
}

internal fun viewerZoomOnRelease(zoom: ViewerZoom): ViewerZoom = if (zoom.scale < 1.05f) ViewerZoom() else zoom

/** Interpolate both components together, then enforce the fitted-image bounds on every frame. */
internal fun viewerZoomAnimationFrame(start: ViewerZoom, target: ViewerZoom, fraction: Float, viewport: Size, image: Size): ViewerZoom {
    val t = fraction.coerceIn(0f, 1f)
    val frame = ViewerZoom(start.scale + (target.scale - start.scale) * t, start.offset + (target.offset - start.offset) * t)
    return viewerZoomTransform(frame, 1f, Offset.Zero, Offset.Zero, viewport, image)
}

/** The handle the viewer reads metadata for: the capture's preview file (its JPEG when it has one). */
internal val WifiCameraCapture.metadataHandle: Long get() = preview.handle

private const val MIME_JPEG = "image/jpeg"
private const val MIME_HEIF = "image/heif"
private const val MIME_RAW = "image/x-sony-arw"

private fun WifiCameraPhoto.viewerFormatName(): String = when (mimeType) {
    MIME_JPEG -> "JPG"
    MIME_HEIF -> "HEIF"
    MIME_RAW -> "RAW"
    else -> filename.substringAfterLast('.', "").uppercase()
}

private val viewerFormatOrder = listOf("JPG", "HEIF", "RAW")

private fun viewerFormatRank(name: String): Int =
    viewerFormatOrder.indexOf(name).let { index -> if (index < 0) viewerFormatOrder.size else index }

/**
 * Format line of a capture, spelled out: "JPG", "RAW", "JPG + RAW", "HEIF + RAW" (JPG, HEIF, RAW
 * order; unknown types by extension). Null when nothing is known. Format names are not localized.
 */
internal fun viewerFormatText(capture: WifiCameraCapture): String? = viewerFormatText(capture.files)

/** Whether [capture] holds RAW files only (no JPEG or HEIF), so the viewer shows an embedded preview. */
internal fun isRawOnlyCapture(capture: WifiCameraCapture): Boolean =
    capture.files.any { it.mimeType == MIME_RAW } &&
            capture.files.none { it.mimeType == MIME_JPEG || it.mimeType == MIME_HEIF }

/** Metadata of [handle] in [state], or null when the state belongs to another photo (stale swipe). */
internal fun PhotoMetadataState.metadataFor(handle: Long): PhotoMetadata? = when (this) {
    PhotoMetadataState.Idle -> null
    is PhotoMetadataState.Loading -> basic?.takeIf { this.handle == handle }
    is PhotoMetadataState.Ready -> metadata.takeIf { it.handle == handle }
    is PhotoMetadataState.Unavailable -> basic?.takeIf { this.handle == handle }
}

/**
 * The single-layer info strip under the photo: "JPG · 8.1 MB" under JPG only, "RAW · 67 MB" under RAW
 * only, "JPG + RAW · 54.6 MB" under JPG+RAW (see [stripFormatLabel]); under "ask each time" every
 * format with its own size, "JPG 6.6 MB / RAW 67 MB", and no total (nothing is assumed).
 *
 * @property formatText the formats a download fetches ([stripFormatLabel]); with [missingFormat] the
 *   strip shows the capture's own formats as "Only RAW" / "Only JPG".
 * @property sizeBytes what the download format would fetch ([captureDownloadSize], the same number as
 *   the grid's size tag and the batch button): JPG only → the JPEG; RAW only → the RAW; JPG+RAW →
 *   every file. A capture without the policy's format shows the size of its originals (what the manual
 *   "Download RAW" / "Download JPG" fetches) and is marked [missingFormat] — it is never downloaded
 *   silently. 0 = no size shown (always so under "ask each time").
 * @property missingFormat the capture has no file of the fixed format (no JPEG under JPG only, no RAW
 *   under RAW only).
 */
internal data class ViewerInfoStrip(
    val formatText: String?,
    val sizeBytes: Long,
    val missingFormat: Boolean,
)

/**
 * Whether the portrait details drawer is up and the viewer below must be hidden from
 * accessibility services (the drawer is modal; the wide layouts' side panel is not — this is
 * false for them because `portrait` is false).
 */
internal fun viewerHidesBackgroundSemantics(portrait: Boolean, drawerOpen: Boolean, hasDetails: Boolean): Boolean =
    portrait && drawerOpen && hasDetails

/** [policy] null = "ask each time": every format with its size, no total, nothing marked. */
internal fun viewerInfoStrip(
    capture: WifiCameraCapture,
    policy: WifiFormatPolicy?,
    saved: Set<WifiPhotoDownload> = emptySet(),
): ViewerInfoStrip {
    if (policy == null) return ViewerInfoStrip(stripFormatLabel(capture, null), 0, missingFormat = false)
    val size = captureDownloadSize(capture, policy, saved)
    // Only the missing-format exception carries a size that will not download (see CaptureDownloadSize).
    return ViewerInfoStrip(
        stripFormatLabel(capture, policy), size.bytes,
        missingFormat = size.reason?.isMissingFormat == true,
    )
}

/**
 * The files a download of [capture] under [policy] aims at — chosen by the download planner itself
 * ([planDownloads]), before the per-file exclusions (already saved, over the download limit) that
 * only decide whether the bytes still have to be fetched. Empty when the policy takes nothing from
 * this capture (JPG only over a RAW / HEIF-only capture, RAW only over a JPG / HEIF-only one). A new
 * policy only changes the planner. [policy] null ("ask each time") aims at every file: the user picks
 * among them when downloading.
 */
internal fun viewerDownloadTargets(capture: WifiCameraCapture, policy: WifiFormatPolicy?): List<WifiCameraPhoto> {
    if (policy == null) return capture.files
    val candidates = capture.copy(files = capture.files.map { it.copy(downloadable = true) })
    val planned = planDownloads(listOf(candidates), policy, emptySet()).files.map { it.handle }.toSet()
    return capture.files.filter { it.handle in planned }
}

/**
 * Format part of the info strip, derived from what the default download format fetches
 * ([viewerDownloadTargets]) so it never contradicts the size next to it: JPG only over a JPG + RAW
 * capture → "JPG"; RAW only → "RAW"; JPG+RAW → every format ("JPG + RAW"). When the policy takes
 * nothing from the capture (no JPEG under JPG only, no RAW under RAW only) it is the capture's own
 * formats, which the strip marks as "Only RAW" / "Only JPG" ([ViewerInfoStrip.missingFormat]). Under
 * "ask each time" ([policy] null) every format with its own size: "JPG 6.6 MB / RAW 67 MB". Null when no
 * format is known.
 */
internal fun stripFormatLabel(capture: WifiCameraCapture, policy: WifiFormatPolicy?): String? {
    if (policy == null) return viewerFormatSizesText(capture.files)
    val targets = viewerDownloadTargets(capture, policy)
    return viewerFormatText(if (targets.isEmpty()) capture.files else targets)
}

/** "JPG 6.6 MB / RAW 67 MB": each format (JPG, HEIF, RAW order) with the size of its files. */
private fun viewerFormatSizesText(files: List<WifiCameraPhoto>): String? {
    val byFormat = files.filter { it.viewerFormatName().isNotBlank() }
        .groupBy { it.viewerFormatName() }
        .toList()
        .sortedBy { (name, _) -> viewerFormatRank(name) }
    if (byFormat.isEmpty()) return null
    return byFormat.joinToString(" / ") { (name, group) ->
        val bytes = group.sumOf { it.size }
        if (bytes > 0) "$name ${formatByteSize(bytes)}" else name
    }
}

/** Format line of a choice of the "ask each time" chooser: the files it fetches, "JPG + RAW". */
internal fun WifiFormatChoice.formatText(): String? = viewerFormatText(plan.files)

private fun viewerFormatText(files: List<WifiCameraPhoto>): String? {
    val names = files.map { it.viewerFormatName() }.filter { it.isNotBlank() }.distinct()
        .sortedBy(::viewerFormatRank)
    return names.takeIf { it.isNotEmpty() }?.joinToString(" + ")
}

/** One file of a capture in the details: its format ("JPG" / "RAW" / "HEIF") and own size. */
internal data class ViewerFileEntry(val format: String, val bytes: Long)

/**
 * A shooting parameter of the details; the label is localized by the UI, values are not. Declared in
 * display order: the one-per-line rows first, then the compact two-column grid ([inGrid]).
 */
internal enum class ViewerExifField(val inGrid: Boolean = false) {
    Camera, Lens, FocalLength,
    Aperture(inGrid = true), Shutter(inGrid = true), Iso(inGrid = true), ExposureBias(inGrid = true),
}

/**
 * Everything the details drawer (portrait) / side panel (wide layouts) shows for one capture, in
 * display order: capture time, resolution, camera, lens, focal length(s), the exposure grid, then the
 * file sizes next to the histogram. The file name (top bar) and the format line (info strip) are not
 * repeated. Every value is optional: what cannot be read is left out, nothing is shown as an empty
 * row.
 *
 * @property files each file's format with its own size (the strip shows only the download total).
 * @property exif shooting parameters in [ViewerExifField] order, only those that were read.
 * @property loading the extended read of this photo is pending: the EXIF rows it may fill show
 *   placeholders of the same height (see [viewerPendingExifFields]).
 */
internal data class ViewerDetails(
    val capturedAt: String?,
    val resolutionText: String?,
    val exif: List<Pair<ViewerExifField, String>>,
    val focalLength35mm: String?,
    val files: List<ViewerFileEntry>,
    val loading: Boolean,
)

/** The shooting parameter rows of [metadata]'s EXIF, missing / blank values left out. */
internal fun viewerExifRows(metadata: PhotoMetadata?): List<Pair<ViewerExifField, String>> {
    val exif = metadata?.exif ?: return emptyList()
    val shutter = exif.exposureTimeText?.let { if (it.endsWith("s")) it else it + "s" }
    val values = mapOf(
        ViewerExifField.Camera to exif.cameraModel?.trim(),
        ViewerExifField.Lens to exif.lensModel?.trim(),
        ViewerExifField.FocalLength to exif.focalLengthText,
        ViewerExifField.Aperture to exif.apertureText,
        ViewerExifField.Shutter to shutter,
        ViewerExifField.Iso to exif.isoText,
        ViewerExifField.ExposureBias to exif.exposureBiasText,
    )
    return ViewerExifField.entries.mapNotNull { field ->
        values[field]?.takeIf { it.isNotBlank() }?.let { field to it }
    }
}

/**
 * The EXIF fields that show a placeholder while [ViewerDetails.loading]: those the read may still
 * fill. Fields that already have a value keep it; the 35 mm equivalent gets no placeholder (it is
 * often equal to the focal length and then left out), so the rows below do not jump when it is.
 */
internal fun viewerPendingExifFields(details: ViewerDetails): List<ViewerExifField> {
    if (!details.loading) return emptyList()
    val known = details.exif.map { it.first }.toSet()
    return ViewerExifField.entries.filter { it !in known }
}

internal fun viewerDetails(capture: WifiCameraCapture, metadataState: PhotoMetadataState): ViewerDetails {
    val metadata = metadataState.metadataFor(capture.metadataHandle)
    val hasDeveloped = capture.files.any { it.mimeType == MIME_JPEG || it.mimeType == MIME_HEIF }
    // The developed image's size: JPEG first, then HEIF, then the metadata of the preview file. RAW
    // object info is not trusted for pixel size, so a RAW-only capture shows no resolution.
    val developed = capture.files.filter { it.mimeType == MIME_JPEG || it.mimeType == MIME_HEIF }
        .sortedBy { if (it.mimeType == MIME_JPEG) 0 else 1 }
    val resolution = developed.firstNotNullOfOrNull { photo ->
        val w = photo.width
        val h = photo.height
        if (w != null && h != null && w > 0 && h > 0) "$w×$h" else null
    } ?: metadata?.takeIf { it.format == PhotoFormat.Jpeg || it.format == PhotoFormat.Heif }?.let {
        it.resolutionText ?: it.exif?.let { e ->
            if (e.pixelWidth != null && e.pixelHeight != null) "${e.pixelWidth}×${e.pixelHeight}" else null
        }
    }
    val files = capture.files.sortedBy { viewerFormatRank(it.viewerFormatName()) }
        .map { ViewerFileEntry(it.viewerFormatName(), it.size) }
    return ViewerDetails(
        capturedAt = viewerCaptureTimeText(capture.preview.capturedAt),
        resolutionText = if (hasDeveloped) resolution else null,
        exif = viewerExifRows(metadata),
        focalLength35mm = metadata?.exif?.let { exif ->
            val focal = exif.focalLengthText
            exif.focalLength35mm?.let { PhotoExif.decimal(it.toDouble(), 0) + "mm" }
                ?.takeIf { focal != null && it != focal }
        },
        files = files,
        loading = metadataState is PhotoMetadataState.Loading && metadataState.handle == capture.metadataHandle,
    )
}

/**
 * Colour of the info strip's format text: "Only RAW" / "Only JPG" (the fixed format is missing) is a warning. The Viewer is dark in
 * both themes, so it uses the photo role [AlphaColors.onPhotoWarning], never the theme's warningText.
 */
internal fun viewerFormatColor(missingFormat: Boolean, colors: AlphaColors): Color =
    if (missingFormat) colors.onPhotoWarning else colors.onPhoto

/**
 * Height of the viewer's bottom action row (download slot + check box): constant across every
 * [ViewerDownloadPhase], so no state change moves the photo / filmstrip. The 48 dp touch target, or
 * one Label line plus a 4 dp margin above and below when a large font scale needs more.
 */
internal fun viewerActionSlotHeight(labelLineHeight: Dp): Dp = maxOf(48.dp, labelLineHeight + 8.dp)

/** Test tag of the viewer's bottom action row. */
internal const val VIEWER_ACTION_ROW_TAG = "viewerActionRow"

/** Test tag of the portrait EXIF bar above the photo ([ViewerExifHud]). */
internal const val VIEWER_EXIF_HUD_TAG = "viewerExifHud"
/** The download control's slot in the portrait dock and the wide panel; it crossfades in place. */
internal const val VIEWER_DOWNLOAD_SLOT_TAG = "viewerDownloadSlot"
/** Test tag of the format tag right after the title of the portrait top bar. */
internal const val VIEWER_FORMAT_TAG = "viewerFormatTag"

/** What the viewer does with its transfer-result snackbar when the transfer status changes. */
internal enum class ViewerNoticeAction { None, Show, Clear }

/**
 * A finished transfer's result (failed / cancelled / conversion failed / no storage access) is
 * shown once, as a snackbar over the page, when the status changes to it; a new transfer clears it.
 * Unchanged status (recomposition, opening the viewer on an old result) does nothing.
 */
internal fun viewerNoticeAction(previous: WifiImageTransferStatus, current: WifiImageTransferStatus): ViewerNoticeAction =
    when {
        previous == current -> ViewerNoticeAction.None
        current == WifiImageTransferStatus.Downloading || current == WifiImageTransferStatus.Converting ->
            ViewerNoticeAction.Clear
        current == WifiImageTransferStatus.Failed || current == WifiImageTransferStatus.Cancelled ||
                current == WifiImageTransferStatus.ConversionFailed || current == WifiImageTransferStatus.PermissionDenied ->
            ViewerNoticeAction.Show
        else -> ViewerNoticeAction.None
    }

/** States of the viewer's single download button. */
internal enum class ViewerDownloadPhase {
    /**
     * "Download": fetches [ViewerDownloadState.downloads] (the fixed format's plan) — or, under "ask
     * each time" with more than one choice ([ViewerDownloadState.asks]), opens the format chooser.
     */
    Ready,
    /** This capture is being downloaded: glass progress capsule with Cancel, swiping locked. */
    Downloading,
    /** Another transfer (a batch) holds the camera: button disabled with a wait hint. */
    OtherTransfer,
    /** The catalog is (re)loading: button disabled. */
    Waiting,
    /** Everything the button would fetch is saved: greyed "Saved", not clickable. */
    Saved,
    /** JPG only and no JPEG: "This photo has no JPG" plus a manual "Download RAW" (never silent). */
    NoJpeg,
    /** RAW only and no RAW: "This photo has no RAW" plus a manual "Download JPG" (never silent). */
    NoRaw,
    /** Over the download limit: disabled with the reason. */
    TooLarge,
}

internal data class ViewerDownloadState(
    val phase: ViewerDownloadPhase,
    /**
     * What a tap fetches (Ready: the fixed format, or the only choice under "ask each time";
     * NoJpeg / NoRaw: the originals). Under "ask each time" with several [choices] every file still to
     * fetch — the chooser decides. Empty otherwise.
     */
    val downloads: List<WifiPhotoDownload> = emptyList(),
    /** NoJpeg / NoRaw: the originals' format ("RAW", "HEIF", "JPG") for "Download RAW" / "Download JPG". */
    val manualFormat: String? = null,
    /** "Ask each time" with more than one format to pick from ([singleFormatChoices]); empty otherwise. */
    val choices: List<WifiFormatChoice> = emptyList(),
    /**
     * Secondary action in [ViewerDownloadPhase.Saved] for a JPG+RAW capture whose JPG is saved
     * under JPG-only mode while its downloadable RAW is not saved yet.
     */
    val alsoDownloadRaw: List<WifiPhotoDownload> = emptyList(),
) {
    val enabled: Boolean
        get() = downloads.isNotEmpty() && (phase == ViewerDownloadPhase.Ready ||
                phase == ViewerDownloadPhase.NoJpeg || phase == ViewerDownloadPhase.NoRaw)

    /** A tap opens the format chooser instead of downloading. */
    val asks: Boolean get() = phase == ViewerDownloadPhase.Ready && choices.size > 1
}

/**
 * The download button of the viewer, from the shared planner (the same one as the grid batch), the
 * saved-file set of this catalog generation and the transfer state. A transfer whose current file
 * belongs to [capture] (or an unnamed one, the viewer being the only single-download source) is this
 * page's download; any other running transfer only disables the button.
 *
 * [policy] null = "ask each time": the choices are the formats this capture has that still need
 * fetching ([singleFormatChoices]); one choice downloads directly, several open the chooser.
 */
internal fun viewerDownloadState(
    capture: WifiCameraCapture,
    policy: WifiFormatPolicy?,
    saved: Set<WifiPhotoDownload>,
    transfer: WifiImageTransferState,
    browserLoading: Boolean,
): ViewerDownloadState {
    if (transfer.busy) {
        val ours = transfer.filename.isBlank() || capture.files.any { it.filename == transfer.filename }
        return ViewerDownloadState(if (ours) ViewerDownloadPhase.Downloading else ViewerDownloadPhase.OtherTransfer)
    }
    if (browserLoading) return ViewerDownloadState(ViewerDownloadPhase.Waiting)
    if (policy == null) return askDownloadState(capture, saved)
    val plan = planDownloads(listOf(capture), policy, saved)
    if (plan.files.isNotEmpty()) return ViewerDownloadState(ViewerDownloadPhase.Ready, plan.downloads)
    return when (plan.mainSkipReason) {
        WifiSkipReason.NoJpeg, WifiSkipReason.NoRaw -> {
            val originals = planDownloads(listOf(capture), WifiFormatPolicy.Original, saved)
            val phase = if (plan.mainSkipReason == WifiSkipReason.NoJpeg) ViewerDownloadPhase.NoJpeg
            else ViewerDownloadPhase.NoRaw
            missingFormatState(capture, originals, phase)
        }
        WifiSkipReason.AlreadySaved -> {
            val remainingRaw = capture.files
                .filter { it.mimeType == MIME_RAW && it.downloadable && WifiPhotoDownload(it.handle) !in saved }
                .map { WifiPhotoDownload(it.handle) }
            ViewerDownloadState(ViewerDownloadPhase.Saved, alsoDownloadRaw = remainingRaw)
        }
        WifiSkipReason.TooLarge -> ViewerDownloadState(ViewerDownloadPhase.TooLarge)
        null -> ViewerDownloadState(ViewerDownloadPhase.Waiting)
    }
}

private fun askDownloadState(capture: WifiCameraCapture, saved: Set<WifiPhotoDownload>): ViewerDownloadState {
    val choices = singleFormatChoices(capture, saved)
    val originals = planDownloads(listOf(capture), WifiFormatPolicy.Original, saved)
    return when {
        choices.size == 1 -> ViewerDownloadState(ViewerDownloadPhase.Ready, choices.single().plan.downloads)
        choices.isNotEmpty() -> ViewerDownloadState(ViewerDownloadPhase.Ready, originals.downloads, choices = choices)
        originals.mainSkipReason == WifiSkipReason.AlreadySaved -> ViewerDownloadState(ViewerDownloadPhase.Saved)
        originals.mainSkipReason == WifiSkipReason.TooLarge -> ViewerDownloadState(ViewerDownloadPhase.TooLarge)
        else -> ViewerDownloadState(ViewerDownloadPhase.Waiting)
    }
}

private fun missingFormatState(
    capture: WifiCameraCapture,
    originals: WifiDownloadPlan,
    phase: ViewerDownloadPhase,
): ViewerDownloadState = when {
    originals.files.isNotEmpty() ->
        ViewerDownloadState(phase, originals.downloads, viewerFormatText(capture))
    originals.mainSkipReason == WifiSkipReason.AlreadySaved -> ViewerDownloadState(ViewerDownloadPhase.Saved)
    else -> ViewerDownloadState(ViewerDownloadPhase.TooLarge)
}

/** Fraction of the current file received, or null while it is unknown (converting / no size yet). */
internal fun viewerTransferFraction(transfer: WifiImageTransferState): Float? =
    if (transfer.totalBytes > 0) (transfer.bytesReceived.toFloat() / transfer.totalBytes).coerceIn(0f, 1f) else null

/**
 * Captures the filmstrip asks thumbnails for: the shown one first, then the visible strip, and a
 * margin of [margin] items on each side of the visible range — never the whole day.
 */
internal fun filmstripThumbnailDemand(
    current: Int,
    visible: IntRange,
    count: Int,
    margin: Int = FILMSTRIP_MARGIN,
): Pair<List<Int>, List<Int>> {
    if (count <= 0) return emptyList<Int>() to emptyList()
    val shown = buildList {
        if (current in 0 until count) add(current)
        for (i in visible) if (i in 0 until count && i != current) add(i)
    }
    val first = if (visible.isEmpty()) current else visible.first
    val last = if (visible.isEmpty()) current else visible.last
    val around = ((first - margin) until first) + ((last + 1)..(last + margin))
    val extra = around.filter { it in 0 until count && it !in shown }
    return shown to extra
}

internal const val FILMSTRIP_MARGIN = 4

private val legacyCaptureTime = Regex("""(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2}).*""")
private val isoCaptureTime = Regex("""(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2}(?::\d{2})?).*""")

/**
 * Second line of the viewer's top bar: the camera's local capture time as "YYYY-MM-DD hh:mm:ss"
 * (legacy PTP `YYYYMMDDThhmmss` and ISO forms; fraction and zone suffix dropped, no conversion).
 * Unknown forms are shown as recorded; null when absent.
 */
internal fun viewerCaptureTimeText(capturedAt: String): String? {
    val value = capturedAt.trim()
    if (value.isEmpty()) return null
    legacyCaptureTime.matchEntire(value)?.let { m ->
        val (y, mo, d, h, mi, s) = m.destructured
        return "$y-$mo-$d $h:$mi:$s"
    }
    isoCaptureTime.matchEntire(value)?.let { m -> return m.groupValues[1] + " " + m.groupValues[2] }
    return value
}

/**
 * Lower part of the portrait photo area (fraction of its height) in which an upward swipe opens the
 * details drawer. The info strip lies inside it. Touches above it belong to the pager alone.
 */
internal const val DETAILS_SWIPE_ZONE_FRACTION = 0.35f

/** Distance (dp) a finger must travel vertically before the drawer opens / closes. */
internal const val DETAILS_SWIPE_DISTANCE_DP = 40

/** A swipe counts as vertical only when it is this many times steeper than it is wide. */
internal const val DETAILS_SWIPE_STEEPNESS = 1.5f

/** Whether a touch going down at [y] of a photo area [height] tall may open the details drawer. */
internal fun inDetailsSwipeZone(y: Float, height: Float): Boolean =
    height > 0f && y in height * (1f - DETAILS_SWIPE_ZONE_FRACTION)..height

/**
 * Whether a finger that went down in the zone and has moved by ([dx], [dy]) opens the drawer: upward,
 * at least [distance] far and clearly vertical. A horizontal page swipe never qualifies (the pager
 * consumes it first, and its slope fails the steepness test).
 */
internal fun detailsSwipeOpens(dx: Float, dy: Float, distance: Float): Boolean =
    dy <= -distance && -dy >= kotlin.math.abs(dx) * DETAILS_SWIPE_STEEPNESS

/** Whether a drag on the drawer's handle by ([dx], [dy]) closes it: downward, far and vertical. */
internal fun detailsSwipeCloses(dx: Float, dy: Float, distance: Float): Boolean =
    dy >= distance && dy >= kotlin.math.abs(dx) * DETAILS_SWIPE_STEEPNESS

/**
 * Whether the viewer asks for the extended (EXIF) read of the shown photo. It no longer depends on
 * the details being visible: as soon as a photo is shown and the pager is at rest the viewer asks,
 * and the loader's debounce (250 ms) turns that into "read once the user stayed on the photo" — so
 * the drawer usually opens with the parameters already there, and opening / closing it never starts
 * or cancels a read. While the pager moves ([swiping]) a pending read is stopped (the photo is being
 * left; the settled page asks again), and while a download or other transfer runs ([transferBusy])
 * nothing is asked (the download interrupts the read; the viewer asks again once it is idle).
 * Neighbouring photos and the rest of the day are never read ahead.
 */
internal fun viewerWantsExtendedMetadata(transferBusy: Boolean, swiping: Boolean): Boolean =
    !transferBusy && !swiping
