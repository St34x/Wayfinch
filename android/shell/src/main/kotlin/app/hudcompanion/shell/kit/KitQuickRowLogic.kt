// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Color.Phone
import app.hudcompanion.uitokens.generated.Color.PhoneDark
import app.hudcompanion.uitokens.generated.Space
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The numbers of the inline Brightness slider (T1.413 round 6, `10-phone-screens.md` section 7.2, UX-APP-125). Android-
 * free, so the JVM tests read the same rules the view uses.
 */
internal object KitSliderMath {
    /** The glasses' brightness level 1:1 (firmware `brightness {autoAdjust, level}`); the app clamps to it. */
    const val MIN: Int = 1
    const val MAX: Int = 100

    /** TalkBack swipe up / down (and the volume keys while focused) moves the level by this much. */
    const val A11Y_STEP: Int = 5

    /** A haptic tick at every crossing of a multiple of this, a stronger one at [MIN] and [MAX]. */
    const val TICK_EVERY: Int = 10

    /** The fill is never narrower than this, so the 24 dp sun at x 12 always sits in it. */
    const val FILL_MIN_DP: Int = Space.Phone.XXL_DP

    /** Glasses sends while dragging: at most one per this many ms (as T1.79), plus the final value on release. */
    const val SEND_INTERVAL_MS: Long = 300L

    fun clamp(level: Int): Int = level.coerceIn(MIN, MAX)

    /** fw = minFill + (cw - minFill) x (level - 1) / 99, in the unit of [trackWidth] and [minFill]. */
    fun fillWidth(
        trackWidth: Float,
        minFill: Float,
        level: Int,
    ): Float = minFill + (trackWidth - minFill) * (clamp(level) - MIN) / (MAX - MIN)

    /**
     * The level after a horizontal drag of [dx] from the touch-down point, which had [start]: the inverse of
     * [fillWidth] (the fill edge follows the finger, no jump to the touch point), towards the end edge = higher (in
     * RTL leftwards = higher), clamped to [MIN]..[MAX].
     */
    fun level(
        start: Int,
        dx: Float,
        track: SliderTrack,
    ): Int {
        val span = track.width - track.minFill
        if (span <= 0f) return clamp(start)
        val towardsEnd = if (track.rtl) -dx else dx
        return clamp(start + (towardsEnd * (MAX - MIN) / span).roundToInt())
    }

    /** The haptic of a move from [old] to [new]: [SliderTick.EDGE] on reaching 1 or 100, [SliderTick.TEN] at 10 %. */
    fun tick(
        old: Int,
        new: Int,
    ): SliderTick =
        when {
            old == new -> SliderTick.NONE
            new == MIN || new == MAX -> SliderTick.EDGE
            old.floorDiv(TICK_EVERY) != new.floorDiv(TICK_EVERY) -> SliderTick.TEN
            else -> SliderTick.NONE
        }

    /** The level after one TalkBack step (+1 = up / forward); clamped. */
    fun step(
        level: Int,
        direction: Int,
    ): Int = clamp(level + direction * A11Y_STEP)
}

/** The haptic a move asks for: none, the 10 % tick, or the stronger one at an end. */
internal enum class SliderTick { NONE, TEN, EDGE }

/** The track of one gesture, in pixels: the tile width, the minimum fill, the touch slop, the direction. */
internal data class SliderTrack(
    val width: Float,
    val minFill: Float,
    val slop: Float,
    val rtl: Boolean,
)

/** What a gesture is: undecided (still within the slop), a horizontal level drag, or a vertical scroll of the page. */
internal enum class SliderPhase { PENDING, DRAG, SCROLL }

/** One move of a gesture: the phase, the level now, whether the level changed and whether the glasses get it now. */
internal data class SliderStep(
    val phase: SliderPhase,
    val level: Int,
    val changed: Boolean,
    val send: Boolean,
)

/** How a gesture ended: a tap (opens PS-23, the level is unchanged), a drag (send [level] as final), or nothing. */
internal sealed interface SliderEnd {
    data object Tap : SliderEnd

    data class Drag(
        val level: Int,
    ) : SliderEnd

    data object None : SliderEnd
}

/**
 * One touch gesture on the slider, from the touch-down at ([downX], [downY]) with level [start]. It stays
 * [SliderPhase.PENDING] inside the slop; past it, |dx| > |dy| makes it a [SliderPhase.DRAG] (the level follows the
 * drag delta from the touch-down point), otherwise a [SliderPhase.SCROLL] that never changes the level. Sends while
 * dragging are throttled to one per [KitSliderMath.SEND_INTERVAL_MS] of event time; the release sends the final value.
 */
internal class KitSliderGesture(
    private val track: SliderTrack,
    private val start: Int,
    private val downX: Float,
    private val downY: Float,
) {
    var phase: SliderPhase = SliderPhase.PENDING
        private set
    var level: Int = KitSliderMath.clamp(start)
        private set
    private var lastSendAt: Long? = null
    private var lastSent: Int? = null

    fun move(
        x: Float,
        y: Float,
        timeMs: Long,
    ): SliderStep {
        val dx = x - downX
        val dy = y - downY
        if (phase == SliderPhase.PENDING && hypot(dx, dy) > track.slop) {
            phase = if (abs(dx) > abs(dy)) SliderPhase.DRAG else SliderPhase.SCROLL
        }
        if (phase != SliderPhase.DRAG) return SliderStep(phase, level, changed = false, send = false)
        val next = KitSliderMath.level(start, dx, track)
        val changed = next != level
        level = next
        val due = lastSendAt.let { it == null || timeMs - it >= KitSliderMath.SEND_INTERVAL_MS }
        val send = changed && due && lastSent != next
        if (send) {
            lastSendAt = timeMs
            lastSent = next
        }
        return SliderStep(phase, level, changed, send)
    }

    fun up(): SliderEnd =
        when (phase) {
            SliderPhase.PENDING -> SliderEnd.Tap
            SliderPhase.DRAG -> SliderEnd.Drag(level)
            SliderPhase.SCROLL -> SliderEnd.None
        }
}

/**
 * What the Brightness tile reads and says, as (visible value, TalkBack state): the word Auto at rest while [auto]
 * brightness is on, the percent of [level] in every other case, and always the percent while a finger [dragging] the
 * tile moves the level (operator 2026-11-16). The visible value and the spoken state are chosen together, so they never
 * name different things.
 */
internal fun sliderLabel(
    texts: KitSliderTexts,
    level: Int,
    auto: Boolean,
    dragging: Boolean,
): Pair<CharSequence, CharSequence> =
    if (auto && !dragging) texts.auto to texts.auto else texts.value(level) to texts.state(level)

/** A small quick tile's kind: a switch with an Off / On state line (Silent mode) or a button that opens a page. */
public enum class KitQuickTileKind { SWITCH, BUTTON }

/** The colours of a small quick tile: its fill, its icon and text, its hairline edge (0 = none). */
internal data class QuickTileLook(
    val fill: Int,
    val content: Int,
    val edge: Int,
)

/**
 * The look of a small quick tile (section 7.2): a card (`surface`, hairline `outline_variant`, `on_surface` content);
 * a switch that is on inverts (fill `accent`, content `on_accent`, no edge), so the state is never colour-only (the
 * state word changes too). A button never inverts.
 */
internal fun quickTileLook(
    kind: KitQuickTileKind,
    on: Boolean,
    night: Boolean,
): QuickTileLook =
    if (kind == KitQuickTileKind.SWITCH && on) {
        QuickTileLook(KitColours.of(Role.ACCENT, night), KitColours.of(Role.ON_ACCENT, night), 0)
    } else {
        QuickTileLook(
            KitColours.of(Role.SURFACE, night),
            KitColours.of(Role.ON_SURFACE, night),
            KitColours.of(Role.OUTLINE_VARIANT, night),
        )
    }

/** The slider colours from the round-6 tokens: track `surface_well`, level fill `slider_fill`. */
internal object SliderColours {
    fun track(night: Boolean): Int = (if (night) PhoneDark.SURFACE_WELL else Phone.SURFACE_WELL).toInt()

    fun fill(night: Boolean): Int = (if (night) PhoneDark.SLIDER_FILL else Phone.SLIDER_FILL).toInt()
}
