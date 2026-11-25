// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.port.Arm
import app.hudcompanion.glasses.text.link.LinkHint

/**
 * What the phone knows of the glasses now, as one immutable value (task GS-2; section 4 of the glasses state sync
 * design, "spec" below): the one source the Home mirror and the diagnostics read. Changed only by
 * [reduceMirror] over a [GlassesMirrorInput]; held by [GlassesMirrorHolder]. Pure Kotlin, no I/O.
 *
 * Rules: `null` = UNKNOWN, the value of every field no input has reported yet; no field is ever set from a guess, so
 * [worn], [displayOn] and [dashboardOpen] stay null until a probe on the glasses names their frame (spec section 6,
 * P1-P4); [inCase] comes from the `0x81` caseInfo push. [updatedAt] holds the wall time (ms) of the input that last set
 * each field, so a screen can show an age; there is no staleness limit (R10). RAM only: [ai] and the pages hold agent
 * text, never logged, exported or stored ([toString] of [AiMirror] prints lengths only).
 *
 * @property link the derived glasses state (G0-G9) and [hint] the plain hint under it; null before the first report.
 * @property arms per arm the link facts of `ArmStamps`.
 * @property battery the glasses level 0..100; [charging], [silent] as the glasses reported them.
 * @property screen who holds the glasses screen: our text wall (latch taken) or the firmware (latch released).
 * @property ourPage the page of ours on the lens now; null after a release, a page shut, a link loss and a revoke.
 * @property lastPage the last page of ours the lens showed: outlives a release and a link loss (Home draws it in grey
 *   while away), dropped by a revoke and a forget.
 * @property foreground the last foreground event of our page, with its wall time.
 * @property dashboardToggles the raw count of native-dashboard toggle frames (0x0D `08 01 1A 00`); it says nothing
 *   about open or closed (one toggle for both edges): [dashboardOpen] stays null until probe P2 proves the edges.
 * @property widgets the dashboard widget texts WE sent to the glasses, in order (empty = none sent); the widget
 *   experiment (row Q24) fills it through [GlassesMirrorInput.WidgetsSent].
 * @property unread the glasses' own unread notification count (settings tag 19) of their last settings report on this
 *   link (NOTIF-COUNT, [GlassesMirrorInput.Unread]); null = not read yet or the link dropped, so Home shows `--`.
 */
internal data class GlassesMirror(
    val link: GlassesState? = null,
    val hint: LinkHint? = null,
    val arms: ArmsMirror = ArmsMirror(),
    val battery: Int? = null,
    val charging: Boolean? = null,
    val silent: Boolean? = null,
    val firmware: FirmwareMirror = FirmwareMirror(),
    val inCase: Boolean? = null,
    val worn: Boolean? = null,
    val displayOn: Boolean? = null,
    val screen: ScreenOwner? = null,
    val ourPage: GlassesPicture? = null,
    val lastPage: GlassesPicture? = null,
    val foreground: ForegroundMirror? = null,
    val dashboardToggles: Int = 0,
    val dashboardOpen: Boolean? = null,
    val ai: AiMirror = AiMirror(),
    val lastGesture: GestureMirror? = null,
    val widgets: List<String> = emptyList(),
    val unread: Int? = null,
    val updatedAt: Map<MirrorField, Long> = emptyMap(),
) {
    /**
     * Whether the glasses display is active (the phone's copy of the glasses screen: green when true, grey when
     * false or null); null = UNKNOWN. Derived, first matching row wins; [displaySource] names the row:
     * 1. [displayOn] when known ([DisplaySource.DISPLAY_FRAME]).
     * 2. No connected [link]: null (a phone without a link knows nothing of the lens).
     * 3. [worn] false: false ([DisplaySource.NOT_WORN]).
     * 4. [ai] phase not IDLE: true ([DisplaySource.AI_WINDOW]).
     * 5. [screen] ours: true ([DisplaySource.OUR_PAGE]).
     * 6. [foreground] ENTER while the screen is not the firmware's: true ([DisplaySource.FOREGROUND_ENTER]).
     * 7. [dashboardOpen] true: true ([DisplaySource.DASHBOARD_OPEN]).
     * 8. Otherwise null: an exit event, the firmware owning the screen or a dashboard toggle count prove neither.
     */
    val displayActive: Boolean? get() = displayReading()?.active

    /** Which row of [displayActive] decided it; null while [displayActive] is null. */
    val displaySource: DisplaySource? get() = displayReading()?.source

    /** When [field] was last set (wall ms); null = never since the start or the last forget. */
    fun updatedAt(field: MirrorField): Long? = updatedAt[field]

    /** This mirror with [fields] stamped at [atMs]: the reducer's one way to set a time (values set by `copy`). */
    fun stamped(
        atMs: Long,
        vararg fields: MirrorField,
    ): GlassesMirror = copy(updatedAt = updatedAt + fields.associateWith { atMs })

    private fun displayReading(): DisplayReading? {
        val connected = link?.isConnected == true
        return when {
            displayOn != null -> DisplayReading(displayOn, DisplaySource.DISPLAY_FRAME)
            !connected -> null
            worn == false -> DisplayReading(false, DisplaySource.NOT_WORN)
            ai.phase != MirrorAiPhase.IDLE -> DisplayReading(true, DisplaySource.AI_WINDOW)
            screen == ScreenOwner.OURS -> DisplayReading(true, DisplaySource.OUR_PAGE)
            foregroundEntered() -> DisplayReading(true, DisplaySource.FOREGROUND_ENTER)
            dashboardOpen == true -> DisplayReading(true, DisplaySource.DASHBOARD_OPEN)
            else -> null
        }
    }

    private fun foregroundEntered(): Boolean =
        foreground?.type == ForegroundType.ENTER && screen != ScreenOwner.FIRMWARE
}

private data class DisplayReading(
    val active: Boolean,
    val source: DisplaySource,
)

/** The row of [GlassesMirror.displayActive] that decided, with its evidence tag (spec section 1 tags). */
internal enum class DisplaySource {
    /** A display on / off frame. UNKNOWN today: no source names one; probe P1 (spec rows 8, P1). */
    DISPLAY_FRAME,

    /** Not worn turns the display off: vendor behaviour, from docs (VB:49); the frame is UNKNOWN (probe P4). */
    NOT_WORN,

    /** The Even AI window is up while a session is not IDLE: [VO] S45:72-78 (WAKE_UP / ENTER frames, spec row 11). */
    AI_WINDOW,

    /** Our text wall holds the screen (the `ScreenRelease` latch taken): [RC] gate/ScreenRelease.kt, spec row 10. */
    OUR_PAGE,

    /** FOREGROUND_ENTER of our page: [VO] S42c:117 (with a page of ours up); without one UNKNOWN (probe P6). */
    FOREGROUND_ENTER,

    /** The native dashboard is open: UNKNOWN until probe P2 proves which toggle edge opens it (spec row 9). */
    DASHBOARD_OPEN,
}

/** Who holds the glasses screen (spec section 4 `screen`). */
internal enum class ScreenOwner {
    /** Our text wall is up: the `ScreenRelease` latch is taken. */
    OURS,

    /** The latch is released or the glasses shut our page: the firmware draws (dashboard, menu, Even AI). */
    FIRMWARE,
}

/** The two arms, as `ArmStamps` names them (LEFT, RIGHT). */
internal enum class ArmSide { LEFT, RIGHT }

/** One arm's link facts; each null = not reported. [lastRxWallMs] is the wall time of the last frame heard. */
internal data class ArmLink(
    val up: Boolean? = null,
    val lastRxWallMs: Long? = null,
    val rssi: Int? = null,
)

internal data class ArmsMirror(
    val left: ArmLink = ArmLink(),
    val right: ArmLink = ArmLink(),
)

/** The firmware versions per arm; null = not reported. */
internal data class FirmwareMirror(
    val left: String? = null,
    val right: String? = null,
)

/** The foreground events of our page (driver sys types 4, 5, 7 and 6; spec row 10). */
internal enum class ForegroundType { ENTER, EXIT, SYSTEM_EXIT, ABNORMAL_EXIT }

internal data class ForegroundMirror(
    val type: ForegroundType,
    val atMs: Long,
)

/** A touch on the glasses; [arm] is the driver's source as `glasses.port.Arm`, null when the driver gave none. */
internal enum class MirrorGesture { TAP, DOUBLE_TAP, SWIPE_UP, SWIPE_DOWN, LONG_PRESS }

internal data class GestureMirror(
    val kind: MirrorGesture,
    val arm: Arm?,
    val atMs: Long,
)

/**
 * The phase of the phone's Even AI session, by name equal to `conversation.NativeAiPhase` (a test pins it), kept here
 * so the core does not depend on the conversation package; IDLE is the only phase without the window.
 */
internal enum class MirrorAiPhase { IDLE, LISTENING, THINKING, ANSWERING, HOLDING }

/**
 * The Even AI part: [phase], the words we sent as the question ([asked]) and the answer so far ([answer]). Agent text:
 * RAM only, never logged; dropped on IDLE, on a new LISTENING and with a revoke ([GlassesMirrorInput.Revoked]).
 */
internal data class AiMirror(
    val phase: MirrorAiPhase = MirrorAiPhase.IDLE,
    val asked: String? = null,
    val answer: String? = null,
) {
    /** Lengths only: the default data-class form would print agent text. */
    override fun toString(): String = "AiMirror(phase=$phase, asked=${asked?.length}, answer=${answer?.length})"
}

/** The fields of [GlassesMirror.updatedAt]. */
internal enum class MirrorField {
    LINK,
    ARM_LEFT,
    ARM_RIGHT,
    BATTERY,
    CHARGING,
    SILENT,
    FIRMWARE_LEFT,
    FIRMWARE_RIGHT,
    IN_CASE,
    WORN,
    DISPLAY_ON,
    SCREEN,
    OUR_PAGE,
    FOREGROUND,
    DASHBOARD_TOGGLES,
    DASHBOARD_OPEN,
    AI_PHASE,
    AI_TEXT,
    GESTURE,
    WIDGETS,
    UNREAD,
}
