package com.sasch.cameragps.sharednew.ui.components.motion

/** Camera tool that shares a connection shell with its entry point. */
enum class ToolKind { Photo, Remote }

/** Identity shared by the two endpoints of a scene. */
sealed interface SceneKey {
    /** Title of a camera identified by its saved association. */
    data class DeviceTitle(val associationKey: String) : SceneKey

    /** Title shared by a settings row and its section. */
    data class SettingsSection(val id: String) : SceneKey

    /** Title shared with the About page. */
    data object HelpAbout : SceneKey

    /** Title shared with the troubleshooting page. */
    data object HelpTroubleshooting : SceneKey

    data class Photo(val captureId: String) : SceneKey

    /** Shell shared by a camera tool entry point and its connection card. */
    data class ToolShell(val cameraKey: String, val tool: ToolKind) : SceneKey
}

/** Motion to use when a flight cannot take place, or as a destination-only entrance. */
enum class FallbackMotion {
    None, PushSlide, PopSlide, ShiftFromEnd, ShiftFromStart, ShiftFromBottom, Fade,
}

/** How an edge commits and presents its destination. */
sealed interface TransitionRecipe {
    /** Immediately presents the destination. */
    data object Instant : TransitionRecipe

    /** The destination slides in from the end side over the stationary source. */
    data object PushSlide : TransitionRecipe

    /** The leaving page slides out over the stationary destination. */
    data object PopSlide : TransitionRecipe

    /** An in-page switch with motion applied to the destination. */
    data class InPlace(val motion: FallbackMotion) : TransitionRecipe

    /** A shared-element handoff with a declared fallback. */
    data class Flight(
        val key: SceneKey,
        val kind: SceneKind,
        val returning: Boolean,
        val fallback: FallbackMotion,
    ) : TransitionRecipe
}

/** Edge recipe and the elapsed-time budget for its destination endpoint to report. */
data class TransitionSpec(
    val recipe: TransitionRecipe,
    val pendingWindowMs: Long = DefaultPendingWindowMs,
)

/** Default destination matching budget in milliseconds. */
const val DefaultPendingWindowMs = 200L

/** Synchronous outcome of an attempt to capture the source. */
sealed interface CaptureResult {
    /** Snapshot accepted and waiting for the destination. */
    data class Captured(val generation: Long) : CaptureResult

    /** Snapshot unavailable. The caller can choose the fallback before committing. */
    data class NotCaptured(val failure: CaptureFailure, val detail: String) : CaptureResult
}

/**
 * Why a source snapshot could not be accepted. [NoSource] and [OutOfBounds] mean the source was
 * not usable, so the caller presents the fallback it declared. [BlockedByOverlay] and
 * [DisabledByPolicy] mean nothing may animate right now, so the destination lands at once.
 * [Interrupted] means the attempt replaced another scene. [NoFlight] means the spec declares no
 * flight at all.
 */
enum class CaptureFailure {
    NoSource,
    OutOfBounds,
    BlockedByOverlay,
    DisabledByPolicy,
    Interrupted,
    NoFlight,
}

/**
 * Destination-only motion published when an accepted snapshot cannot start or finish a flight.
 * [afterTakeoff] is set when the flight was already on screen: the destination is visible by
 * then, so it stays as it is instead of fading in again, and only the shared element lands
 * at once. [waitedMs] is the whole time the handoff waited for the target, in the pending
 * window and in flight.
 */
data class SceneFallbackEvent(
    val key: Any,
    val generation: Long,
    val kind: SceneKind,
    val returning: Boolean,
    val motion: FallbackMotion,
    val waitedMs: Long,
    val reason: String,
    val afterTakeoff: Boolean = false,
)

/** Shared element rendered by the scene layer. */
enum class SceneKind { Title, Shell, Photo }

enum class ScenePhotoRole { Grid, Viewer }
