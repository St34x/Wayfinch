// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conformance

import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import java.util.Locale
import kotlin.math.abs

/** One measured element, in dp from the top-left corner of the window. */
data class Box(
    val name: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val kind: Kind,
    /** Inside a scroll container: it may lie beyond the window at rest. */
    val scrolls: Boolean = false,
    /** A text whose layout is taller than the view: the last lines are cut off. */
    val textCut: Boolean = false,
) {
    /** TARGET: an element the user taps or types into. TEXT: a label, only measured for the margin. */
    enum class Kind { TARGET, TEXT }

    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun contains(other: Box): Boolean =
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom
}

/** The rules of UX-APP-103 and UX-APP-113. */
enum class ConformanceRule {
    /** A target under 48 dp in either direction. */
    TARGET_SIZE,

    /** Two targets (neither inside the other) closer than 8 dp, or overlapping. */
    NEIGHBOUR_GAP,

    /** The leftmost or rightmost element is not 16 dp from the window edge. */
    MARGIN,

    /** An element outside the window that is not inside a scroll container. */
    OFF_SCREEN,

    /** A text cut off by its own view (200 % font). */
    TEXT_CUT,
}

data class Finding(
    val rule: ConformanceRule,
    val subject: String,
    val detail: String,
) {
    override fun toString(): String = "$rule $subject: $detail"
}

/** The pure checks over measured boxes; no Android class, so a table test can feed it any shape. */
object GeometryRules {
    val minTargetDp = Size.TOUCH_MIN_DP.toFloat()
    val minGapDp = Space.GROUP_DP.toFloat()
    val marginDp = Space.Phone.MARGIN_DP.toFloat()

    /** Rounding of whole pixels at a density of 2 or more is below half a dp; one dp is the tolerance. */
    const val TOLERANCE_DP = 1f

    fun check(
        boxes: List<Box>,
        windowWidthDp: Float,
        windowHeightDp: Float,
    ): List<Finding> {
        val targets = boxes.filter { it.kind == Box.Kind.TARGET }
        return targetSizes(targets) +
            neighbourGaps(targets) +
            margins(boxes, windowWidthDp) +
            offScreen(boxes, windowWidthDp, windowHeightDp) +
            boxes.filter { it.textCut }.map {
                Finding(
                    ConformanceRule.TEXT_CUT,
                    it.name,
                    "the text is cut off by its view",
                )
            }
    }

    private fun targetSizes(targets: List<Box>): List<Finding> =
        targets
            .filter { it.width < minTargetDp - TOLERANCE_DP || it.height < minTargetDp - TOLERANCE_DP }
            .map {
                Finding(
                    ConformanceRule.TARGET_SIZE,
                    it.name,
                    "${dp(it.width)} x ${dp(it.height)} dp, at least ${dp(minTargetDp)}",
                )
            }

    private fun neighbourGaps(targets: List<Box>): List<Finding> =
        targets.indices.flatMap { i ->
            (i + 1 until targets.size).mapNotNull { j -> gapFinding(targets[i], targets[j]) }
        }

    /** The separation is the larger of the two axis gaps: negative when the boxes overlap on both axes. */
    private fun gapFinding(
        a: Box,
        b: Box,
    ): Finding? {
        val gap = separation(a, b)
        if (gap == null || gap >= minGapDp - TOLERANCE_DP) return null
        val what = if (gap < 0f) "overlap" else "${dp(gap)} dp apart, at least ${dp(minGapDp)}"
        return Finding(ConformanceRule.NEIGHBOUR_GAP, "${a.name} / ${b.name}", what)
    }

    /** Null for a box inside the other (a row and its switch are not neighbours). */
    private fun separation(
        a: Box,
        b: Box,
    ): Float? =
        if (a.contains(b) || b.contains(a)) {
            null
        } else {
            maxOf(a.left - b.right, b.left - a.right, a.top - b.bottom, b.top - a.bottom)
        }

    private fun margins(
        boxes: List<Box>,
        windowWidthDp: Float,
    ): List<Finding> {
        if (boxes.isEmpty()) return emptyList()
        val left = boxes.minOf { it.left }
        val right = windowWidthDp - boxes.maxOf { it.right }
        return listOfNotNull(
            marginFinding("left edge", left),
            marginFinding("right edge", right),
        )
    }

    private fun marginFinding(
        side: String,
        actual: Float,
    ): Finding? =
        if (abs(actual - marginDp) <= TOLERANCE_DP) {
            null
        } else {
            Finding(ConformanceRule.MARGIN, side, "${dp(actual)} dp from the window edge, expected ${dp(marginDp)}")
        }

    private fun offScreen(
        boxes: List<Box>,
        windowWidthDp: Float,
        windowHeightDp: Float,
    ): List<Finding> =
        boxes
            .filter { !it.scrolls }
            .filter {
                it.left < -TOLERANCE_DP || it.top < -TOLERANCE_DP ||
                    it.right > windowWidthDp + TOLERANCE_DP || it.bottom > windowHeightDp + TOLERANCE_DP
            }.map {
                Finding(
                    ConformanceRule.OFF_SCREEN,
                    it.name,
                    "[${dp(it.left)},${dp(it.top)} - ${dp(it.right)},${dp(it.bottom)}] outside the window " +
                        "${dp(windowWidthDp)} x ${dp(windowHeightDp)} dp, not in a scroll container",
                )
            }

    private fun dp(value: Float): String =
        if (value % 1f == 0f) value.toInt().toString() else String.format(Locale.ROOT, "%.1f", value)
}
