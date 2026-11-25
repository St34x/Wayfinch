// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.port.Arm
import app.hudcompanion.glasses.text.link.LinkHint

/**
 * One fact for [reduceMirror] (spec section 4 "Inputs"), stamped with the wall time [atMs] it was seen. A nullable
 * argument that is null means "not reported": the mirror field and its stamp stay as they were. Grouped by the part
 * of [GlassesMirror] they change. Nothing sends these yet: the driver events are wired by GS-1 / GS-3.
 */
internal sealed interface GlassesMirrorInput {
    val atMs: Long

    /** Link and status facts of the glasses. */
    sealed interface Status : GlassesMirrorInput

    /** What the lens shows and how the user touches it. */
    sealed interface Lens : GlassesMirrorInput

    /** The Even AI session. */
    sealed interface Ai : GlassesMirrorInput

    /** Identity events of the phone: revoke and forget. */
    sealed interface Life : GlassesMirrorInput

    /**
     * The derived glasses state changed. A [state] that is not connected also makes every "lens now" field UNKNOWN
     * again ([GlassesMirror.screen], `ourPage`, `foreground`, `displayOn`, `dashboardOpen`): a frame of the next link
     * has to prove them; `lastPage` and the status values stay with their age.
     */
    data class Link(
        val state: GlassesState,
        val hint: LinkHint?,
        override val atMs: Long,
    ) : Status

    /** The link facts of one arm, as a whole (from `ArmStamps` and the arm's GATT state). */
    data class ArmReport(
        val side: ArmSide,
        val link: ArmLink,
        override val atMs: Long,
    ) : Status

    /** A battery reply (0x09 field 4.{12} / {13}); a [level] outside 0..100 counts as not reported. */
    data class Battery(
        val level: Int?,
        val charging: Boolean?,
        override val atMs: Long,
    ) : Status

    /** Silent mode as the glasses pushed it (0x09 cmd 3 field 5.{2}, spec N3). */
    data class Silent(
        val on: Boolean,
        override val atMs: Long,
    ) : Status

    /** One arm's firmware version (0x09 reply 4.{5} / 4.{6}). */
    data class Firmware(
        val side: ArmSide,
        val version: String,
        override val atMs: Long,
    ) : Status

    /** In the case or out: from the `0x81` caseInfo push (`CaseInfo.inCase`), sent by `service/CaseWatch`. */
    data class InCase(
        val inCase: Boolean,
        override val atMs: Long,
    ) : Status

    /**
     * NOTIF-COUNT: the glasses' unread notification count (settings tag 19) of their settings report, sent by
     * `GlassesControls.publish`. Unlike the other inputs, a null [count] is a report too: the port reports nothing
     * known (before the first read of a link, after a drop), so the mirror's count is unknown again.
     */
    data class Unread(
        val count: Int?,
        override val atMs: Long,
    ) : Status

    /** Worn or not: only from a frame probe P4 proved (no caller until then). */
    data class Worn(
        val worn: Boolean,
        override val atMs: Long,
    ) : Status

    /** Display on or off: only from a frame probe P1 proved (no caller until then). */
    data class DisplayOn(
        val on: Boolean,
        override val atMs: Long,
    ) : Status

    /** Our text wall took the screen (the latch is taken) and shows [page]; each new page of ours comes as one. */
    data class ScreenTaken(
        val page: GlassesPicture,
        override val atMs: Long,
    ) : Lens

    /** We gave the screen to the firmware (`releaseScreen`, the latch released): no page of ours is up. */
    data class ScreenReleased(
        override val atMs: Long,
    ) : Lens

    /** The glasses shut our page (0xE0 cmd 9/10 or result 9, spec N4): no page of ours is up, the firmware draws. */
    data class PageShut(
        override val atMs: Long,
    ) : Lens

    /** A foreground event of our page (driver sys types 4, 5, 7, 6; spec N1). */
    data class Foreground(
        val type: ForegroundType,
        override val atMs: Long,
    ) : Lens

    /** One native-dashboard toggle frame (0x0D `08 01 1A 00`, spec N2): counted, open/closed not known. */
    data class DashboardToggle(
        override val atMs: Long,
    ) : Lens

    /** The native dashboard opened or closed: only once probe P2 proved the toggle edges (no caller until then). */
    data class DashboardOpen(
        val open: Boolean,
        override val atMs: Long,
    ) : Lens

    /** One touch gesture. */
    data class Gesture(
        val kind: MirrorGesture,
        val arm: Arm?,
        override val atMs: Long,
    ) : Lens

    /** The dashboard widget texts we sent, in order (row Q24 sends one: `Wayfinch widget OK`); replaces the list. */
    data class WidgetsSent(
        val texts: List<String>,
        override val atMs: Long,
    ) : Lens

    /** The phone's Even AI session entered [phase]; IDLE and LISTENING drop the texts of the turn before. */
    data class AiPhase(
        val phase: MirrorAiPhase,
        override val atMs: Long,
    ) : Ai

    /** The words we sent as the question ([AiPart.ASKED]) or the answer so far ([AiPart.ANSWER]); none while IDLE. */
    data class AiText(
        val part: AiPart,
        val text: String,
        override val atMs: Long,
    ) : Ai {
        /** The length only: [text] is agent text. */
        override fun toString(): String = "AiText(part=$part, text=${text.length}, atMs=$atMs)"
    }

    /** The link was revoked (as `GlassesController.dropPages`): every page and agent text of the old identity goes. */
    data class Revoked(
        override val atMs: Long,
    ) : Life

    /** "Forget glasses": nothing of the glasses is kept; every field is UNKNOWN again. */
    data class Forgot(
        override val atMs: Long,
    ) : Life
}

/** Which Even AI text an [GlassesMirrorInput.AiText] carries. */
internal enum class AiPart { ASKED, ANSWER }
