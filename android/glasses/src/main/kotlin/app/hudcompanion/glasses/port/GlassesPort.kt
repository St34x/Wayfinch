// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageLayout
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.page.Refusal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The dashboard's one glasses API: the page operations of `G2Page` plus the driver's events. There is no method that
 * takes bytes, a base64 string or coordinates for an image: a picture is a [PageImage] for a declared tile id, and
 * everything reaches the glasses through the frame gate.
 *
 * One page per link. After [GlassesEvent.LinkDown] (and on the first [GlassesEvent.LinkUp]) nothing is declared:
 * [declare] again, then [setText] / [setImage]. Every call is refused with `Refusal.LINK_DOWN` while there is no link.
 */
@Suppress("TooManyFunctions") // reason: the page calls plus the six display-settings calls (T1.462, HEADUP-DRV)
public interface GlassesPort {
    public val events: Flow<GlassesEvent>

    /** True while the glasses mic streams; always false in v1 (audio stays denied by the gate). */
    public val micStreaming: Boolean

    /**
     * True from a sent [declare] or [relayout] until the create frame of that page change has left the gate. A capture
     * start waits for false. The driver reports no completion, so this is the page owner's evidence, not an ACK.
     */
    public val rebuildPending: Boolean

    /**
     * What the glasses page shows now (T1.417), read-only and RAM only; it holds agent text, so do not log it. Set
     * after each call that handed the driver a frame, null before the first one of a link and after [release],
     * a lost link or [GlassesEvent.PageLost]. A refused or unchanged call leaves it as it was.
     */
    public val picture: StateFlow<GlassesPicture?>

    public fun declare(layout: PageLayout): PageOutcome

    public fun relayout(layout: PageLayout): PageOutcome

    public fun setText(
        id: String,
        text: String,
    ): PageOutcome

    public fun setImage(
        id: String,
        image: PageImage,
    ): PageOutcome

    /** Ends the glasses session (shutdown frame, disconnect, veto); later calls are refused. */
    public fun release()

    /**
     * Gives the screen to the firmware dashboard (T1.441): our page is closed (`0xE0:9`, the link stays), and the hub
     * heartbeat and page creates are held until the next [declare] / [relayout] or text-path answer takes it back.
     * [picture] is null after it. Refused with `LINK_DOWN` without a link; this default refuses always.
     */
    public fun releaseScreen(): PageOutcome = PageOutcome.Refused(Refusal.LINK_DOWN)

    /**
     * T1.462: the display settings the glasses reported on this link: the settings read the driver sends at connect
     * and with its info reads (`0x09:2`), and the glasses' silent push; [GlassesSettings.UNKNOWN] without a link.
     * This default never changes.
     */
    public val settings: StateFlow<GlassesSettings> get() = MutableStateFlow(GlassesSettings.UNKNOWN)

    /**
     * T1.462: manual brightness at the firmware's [level]: the auto-0 frame, then the level frame (`0x09:1`, through
     * the gate's settings row). True only when the link is up and every frame passed the gate; this default refuses.
     */
    public fun setBrightness(level: Int): Boolean = false

    /** T1.462: the auto brightness frame alone ([on] or off); true as for [setBrightness]. */
    public fun setAutoBrightness(on: Boolean): Boolean = false

    /** T1.462: the firmware's silent mode ([on] or off), the frame of the original app; true as for [setBrightness]. */
    public fun setSilent(on: Boolean): Boolean = false

    /** T1.462: the screen [height] (0..12) frame, then the [distance] (0..2) frame; true as for [setBrightness]. */
    public fun setPosition(
        height: Int,
        distance: Int,
    ): Boolean = false

    /**
     * HEADUP-DRV: the head-up switch alone ([on] = lifting the head opens the firmware dashboard, off = it does not),
     * one `0x09:1` frame, then one settings read so [settings] shows what the glasses hold; true as for
     * [setBrightness].
     */
    public fun setHeadUp(on: Boolean): Boolean = false

    /**
     * HEADUP-DRV: the head-up angle in [degrees] through the driver's own write: the switch-on frame, then the angle
     * frame (the driver clamps to 0..60), then one settings read; true only when both frames passed the gate.
     */
    public fun setHeadUpAngle(degrees: Int): Boolean = false

    /**
     * NOTIF-COUNT: one settings read (`0x09:2`) alone, so [settings] shows what the glasses hold now (their unread
     * count changes with no push of theirs); no value is written. True only when the link is up and the read frame
     * passed the gate; this default refuses.
     */
    public fun refreshSettings(): Boolean = false
}

/** What the glasses did, as the dashboard needs it. */
public sealed interface GlassesEvent {
    /** A link completed auth: the page is empty, [GlassesPort.declare] it. */
    public data object LinkUp : GlassesEvent

    /** The link dropped or was released. */
    public data object LinkDown : GlassesEvent

    /** The declared page was replaced (the text path ran): [GlassesPort.declare] again. */
    public data object PageLost : GlassesEvent

    /** [level] is a percentage, or null (unknown) when the driver sent a value outside 0..100; [device] is `g2`. */
    public data class Battery(
        val level: Int?,
        val charging: Boolean,
        val device: String,
    ) : GlassesEvent

    /** One touch gesture; [source] is the driver's source number, null stays null (the ring uses another one). */
    public data class Gesture(
        val kind: GestureKind,
        val source: Int?,
    ) : GlassesEvent

    /** A hold reached (driver sys event 9) on [arm]; the release (event 10) gives no event. */
    public data class LongPress(
        val arm: Arm,
    ) : GlassesEvent
}

public enum class GestureKind { TAP, DOUBLE_TAP, SWIPE_UP, SWIPE_DOWN }

/**
 * Where a hold came from, by the driver's source number ([source] = position + 1, pinned by a test): 1 and 3 are the
 * two temples (which one is left is not established, HW15), 2 the ring relayed by the glasses (S42 run 4). No other
 * number is an arm.
 */
public enum class Arm {
    TEMPLE_1,
    RING,
    TEMPLE_3,
    ;

    public val source: Int get() = ordinal + 1
}
