// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

/**
 * The data of the agent chip (design system 5.1, the operator's mockup v2 of 2026-11-15): the agent [names] in drum
 * order (the screen puts the home agent first) and the index of the [picked] one, the agent he writes to.
 */
public data class KitAgentSpec(
    val names: List<String>,
    val picked: Int,
)

/**
 * The pure rules of the agent chip and its strip (mockup v2 notes, the chip loop of 2026-11-22): from two names on
 * there is a chip (one agent: no chip, no drum); from three names on the strip is an endless loop in both directions
 * (past the last name comes the first), with two it stops at both ends; the highlighted name is fully opaque and its
 * neighbours fall to 90, 80 and 70 %.
 */
public object KitAgentDrum {
    /** Whether a chip is drawn for [count] names: one agent has no chip and no drum. */
    public fun shown(count: Int): Boolean = count >= MIN_NAMES

    /** Whether the strip of [count] names loops (the operator: no loop below three agents). */
    public fun loops(count: Int): Boolean = count >= LOOP_NAMES

    /** [index] moved by [steps] names among [count]: round the loop from three names on, else held at the ends. */
    public fun step(
        index: Int,
        steps: Int,
        count: Int,
    ): Int =
        when {
            count <= 0 -> 0
            loops(count) -> (index + steps).mod(count)
            else -> (index + steps).coerceIn(0, count - 1)
        }

    /**
     * The indices the strip draws for the highlighted [centre] among [count] names, left to right: never a name twice;
     * in the loop as many on each side as fit without a repeat (an even count draws the opposite name on the right),
     * at most the faded neighbours; without the loop only the names that exist on each side.
     */
    public fun window(
        centre: Int,
        count: Int,
    ): List<Int> {
        val reach = FADE.size - 1
        val left = minOf(reach, (count - 1) / 2)
        val right = minOf(reach, count - 1 - left)
        return when {
            count <= 0 -> emptyList()
            !loops(count) -> (0 until count).filter { kotlin.math.abs(it - centre) <= reach }
            else -> (-left..right).map { (centre + it).mod(count) }
        }
    }

    /** The opacity in percent of a name [distance] names from the highlighted one: 100, 90, 80, 70; 0 = not drawn. */
    public fun alphaPercent(distance: Int): Int = FADE.getOrElse(kotlin.math.abs(distance)) { 0 }

    /**
     * The names a horizontal swipe of [dragPx] turns the strip by, one per [stepPx]: a swipe to the left brings the
     * next name (positive), to the right the previous one (negative).
     */
    public fun stepsOf(
        dragPx: Float,
        stepPx: Int,
    ): Int = if (stepPx <= 0) 0 else (-dragPx / stepPx).toInt()

    /** The 1-based position TalkBack reads (`Agent, <name>, <i> of <n>`). */
    public fun position(spec: KitAgentSpec): Int = spec.picked + 1

    private const val MIN_NAMES = 2
    private const val LOOP_NAMES = 3
    private const val FULL_PERCENT = 100
    private const val NEAR_PERCENT = 90
    private const val MIDDLE_PERCENT = 80
    private const val FAR_PERCENT = 70
    private val FADE = listOf(FULL_PERCENT, NEAR_PERCENT, MIDDLE_PERCENT, FAR_PERCENT)
}
