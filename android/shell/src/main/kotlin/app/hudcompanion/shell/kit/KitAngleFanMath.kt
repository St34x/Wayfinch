// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** A point in pixels of the fan's box (x to the right, y down). */
internal data class FanPoint(
    val x: Float,
    val y: Float,
)

/** The dp numbers of the fan (design settings-subpages section 4, anatomy A to I), each read from a token. */
internal object FanDp {
    /** A: the head box, `size.phone.icon_l` (the 32 x 32 glyph, a 1.5 dp cell). */
    const val HEAD: Int = KitGeometry.ICON_L_DP

    /** The pivot sits this far in front of the head box (`space.phone.xs`). */
    const val PIVOT_GAP: Int = KitGeometry.FAN_PIVOT_GAP_DP

    /** The room the widest value label needs right of the arc at 0 degrees (`space.xxl` + `space.s`). */
    const val VALUE_ROOM: Int = KitGeometry.FAN_VALUE_ROOM_DP

    /** H: the value is centred this far outside the arc, on the angle's ray (`space.xl` + `space.xs`). */
    const val VALUE_OUT: Int = KitGeometry.FAN_VALUE_OUT_DP

    /** D: a tick is this long, inward from the arc (`space.s`); a label is centred this far inside it (`space.l`). */
    const val TICK: Int = KitGeometry.FAN_TICK_DP
    const val LABEL_IN: Int = KitGeometry.FAN_LABEL_IN_DP

    /** B, C, the ticks and the handle's edge are 2 dp, the 60 degree edge and the dashed angle arc 1 dp. */
    const val LINE: Int = KitGeometry.FAN_LINE_DP
    const val HAIRLINE: Int = KitGeometry.FAN_HAIRLINE_DP

    /** The line from the pivot to the handle (the 15 degree line at rest) is 1.5 dp (operator, 2026-11-18). */
    const val ANGLE_LINE: Float = KitGeometry.FAN_ANGLE_LINE_DP

    /** G: the handle is 24 x 32 with a 16 dp arrows glyph; its touch target is 48 x 48. */
    const val HANDLE_W: Int = KitGeometry.FAN_HANDLE_W_DP
    const val HANDLE_H: Int = KitGeometry.FAN_HANDLE_H_DP
    const val HANDLE_ICON: Int = KitGeometry.FAN_HANDLE_ICON_DP
    const val HANDLE_RADIUS: Int = KitGeometry.FAN_HANDLE_RADIUS_DP
    const val TARGET: Int = KitGeometry.FAN_TARGET_DP

    /** The call-out F starts this far (`space.phone.xs`) right of its underline's start and sits 3 dp above it. */
    const val CALLOUT_INSET: Int = KitGeometry.FAN_CALLOUT_INSET_DP
    const val CALLOUT_LIFT: Int = KitGeometry.FAN_CALLOUT_LIFT_DP
}

/** The proportions of the fan that are no dp: fractions of the radius, whole degrees. */
internal object FanRatio {
    /** E: the dashed angle arc is at 0.36 of the radius. */
    const val ANGLE_ARC: Float = 0.36f

    /** F: the underline of the call-out runs from 0.15 left of the pivot to 0.26 right of it, 0.82 up. */
    const val CALLOUT_FROM: Float = -0.15f
    const val CALLOUT_TO: Float = 0.26f
    const val CALLOUT_UP: Float = 0.82f

    /** The head's lens centre is row 14.5 of its 32: the 0 degree line starts at eye level. */
    const val EYE_ROW: Float = 14.5f / PixelGrid.HUGE

    /** The label at the far edge sits this many degrees inside it, so it stays under the edge line. */
    const val EDGE_LABEL_DEG: Int = 3

    /** The dashed angle arc has a dash and a gap of this many degrees. */
    const val DASH_DEG: Float = 2f
    const val HALF_TURN: Float = 180f
}

/** The two fills of the fan's zone: the light theme's `attention`, the dark theme's grey `surface_variant`. */
internal object FanColours {
    fun zone(night: Boolean): Int = KitColours.of(Role.FAN_ZONE, night)
}

/** The box a fan is laid out in: [widthPx] wide at [dp] pixels per dp; its widest value is 2 x [valueHalfWidthPx]. */
internal data class FanBox(
    val widthPx: Float,
    val dp: Float,
    val titleLinePx: Float,
    val valueHalfWidthPx: Float,
)

/**
 * The geometry of one fan in pixels, for the angles [ends] in a [box]: the pivot, the radius, the box's height and
 * every point of the drawing. Android-free, so the JVM test reads the numbers the view draws.
 *
 * The radius is `width - head - gap - room`, where the room is the larger of 56 dp and what the widest value label
 * needs, so a larger font shrinks the fan and never cuts `60°`. The box is high enough for the value of the far
 * edge (a title line high, centred on its ray) above the pivot and for the head below it.
 */
internal class FanGeometry(
    val ends: IntRange,
    box: FanBox,
) {
    val dp: Float = box.dp
    val pivotX: Float = (FanDp.HEAD + FanDp.PIVOT_GAP) * dp
    private val room: Float = max(FanDp.VALUE_ROOM * dp, FanDp.VALUE_OUT * dp + box.valueHalfWidthPx)
    val radius: Float = max(box.widthPx - pivotX - room, 0f)
    val valueOut: Float = FanDp.VALUE_OUT * dp

    /** The pivot's y: the far edge's value label fits above it. */
    val pivotY: Float = (radius + valueOut) * sin(rad(ends.last.toFloat())) + box.titleLinePx / 2 + FanDp.LINE * dp

    /** The box's height: the pivot's y, the part of the head below its eye and the gap below the head. */
    val heightPx: Float = pivotY + FanDp.HEAD * dp * (1 - FanRatio.EYE_ROW) + FanDp.PIVOT_GAP * dp

    /** The head box's top: its lens row is on the pivot. */
    val headTop: Float = pivotY - FanDp.HEAD * dp * FanRatio.EYE_ROW

    fun clamp(angle: Int): Int = angle.coerceIn(ends)

    /** [dp] density-independent pixels in pixels. */
    fun scaled(dp: Int): Float = dp * this.dp

    /** The length of the arc of [degrees] at the radius [r], in pixels. */
    fun arc(
        r: Float,
        degrees: Float,
    ): Float = r * rad(degrees)

    /** The point at [r] from the pivot on the ray of [degrees] (0 forward, up is positive). */
    fun point(
        r: Float,
        degrees: Float,
    ): FanPoint = FanPoint(pivotX + r * cos(rad(degrees)), pivotY - r * sin(rad(degrees)))

    /** The centre of the handle for [angle]: on the arc. */
    fun handle(angle: Int): FanPoint = point(radius, angle.toFloat())

    /** The centre of the value label for [angle]. */
    fun value(angle: Int): FanPoint = point(radius + valueOut, angle.toFloat())

    /**
     * The angle of a touch at ([x], [y]): its angle around the pivot, clamped to the range and rounded to a whole
     * degree. Null when the touch is on the pivot itself, where there is no angle.
     */
    fun angleAt(
        x: Float,
        y: Float,
    ): Int? {
        val dx = x - pivotX
        val dy = pivotY - y
        if (hypot(dx, dy) < 1f) return null
        return clamp((atan2(dy, dx) * FanRatio.HALF_TURN / PI.toFloat()).roundToInt())
    }

    /** True when ([x], [y]) is inside the 48 dp target of the handle at [angle]. */
    fun hitsHandle(
        angle: Int,
        x: Float,
        y: Float,
    ): Boolean {
        val at = handle(angle)
        val half = FanDp.TARGET * dp / 2
        return x >= at.x - half && x <= at.x + half && y >= at.y - half && y <= at.y + half
    }

    /** The angles that carry a tick and a label: the first of [ends], then every [step] up to the last. */
    fun labelled(step: Int): List<Int> =
        generateSequence(ends.first) { it + step }.takeWhile { it <= ends.last }.toList()

    private fun rad(degrees: Float): Float = degrees * PI.toFloat() / FanRatio.HALF_TURN
}

/** The haptic of a move from [old] to [new]: [SliderTick.EDGE] at either end, [SliderTick.TEN] at a drawn tick. */
internal fun fanTick(
    old: Int,
    new: Int,
    ends: IntRange,
    every: Int,
): SliderTick =
    when {
        old == new -> SliderTick.NONE
        new == ends.first || new == ends.last -> SliderTick.EDGE
        (old - ends.first).floorDiv(every) != (new - ends.first).floorDiv(every) -> SliderTick.TEN
        else -> SliderTick.NONE
    }

/** The angle after one TalkBack step ([direction] +1 = up, -1 = down) of [step] degrees, clamped to [ends]. */
internal fun fanStep(
    angle: Int,
    direction: Int,
    step: Int,
    ends: IntRange,
): Int = (angle + direction * step).coerceIn(ends)

/** One move of a drag: the angle now, whether it changed, whether the glasses get it now. */
internal data class FanStep(
    val angle: Int,
    val changed: Boolean,
    val send: Boolean,
)

/**
 * One drag of the handle, from a touch-down on it with [start]: the angle follows the touch's angle around the pivot
 * (whole degrees, clamped). Sends while dragging are throttled to one per [KitSliderMath.SEND_INTERVAL_MS] of event
 * time (the Brightness slider's rule); the release sends the final angle when the drag changed it.
 */
internal class KitFanDrag(
    private val geometry: FanGeometry,
    start: Int,
) {
    var angle: Int = geometry.clamp(start)
        private set
    private var lastSendAt: Long? = null
    private var lastSent: Int? = null
    private val first: Int = angle

    fun move(
        x: Float,
        y: Float,
        timeMs: Long,
    ): FanStep {
        val next = geometry.angleAt(x, y) ?: return FanStep(angle, changed = false, send = false)
        val changed = next != angle
        angle = next
        val due = lastSendAt.let { it == null || timeMs - it >= KitSliderMath.SEND_INTERVAL_MS }
        val send = changed && due && lastSent != next
        if (send) {
            lastSendAt = timeMs
            lastSent = next
        }
        return FanStep(next, changed, send)
    }

    /** The final angle to send at the release, or null when the glasses have it (the last one sent, else the start). */
    fun up(): Int? = angle.takeIf { it != (lastSent ?: first) }
}
