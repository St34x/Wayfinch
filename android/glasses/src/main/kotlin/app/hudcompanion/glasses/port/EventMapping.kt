// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

/** The driver's raw values as [GlassesEvent]s. Unknown gesture names give null: the port invents no gesture. */
internal object EventMapping {
    private const val MAX_PERCENT = 100
    const val G2_DEVICE = "g2"

    /** The driver's sys event "hold reached"; 10 (release) and every other type give no event. */
    const val HOLD = 9

    /** The one content-free line for a hold whose source is no [Arm] (no source value, no frame bytes). */
    const val HOLD_DROPPED = "glasses: hold from no known source dropped"

    fun battery(
        level: Int,
        charging: Boolean,
    ): GlassesEvent.Battery = GlassesEvent.Battery(level.takeIf { it in 0..MAX_PERCENT }, charging, G2_DEVICE)

    fun gesture(
        name: String,
        source: Int?,
    ): GlassesEvent.Gesture? =
        when (name) {
            "single_tap" -> GestureKind.TAP
            "double_tap" -> GestureKind.DOUBLE_TAP
            "swipe_up" -> GestureKind.SWIPE_UP
            "swipe_down" -> GestureKind.SWIPE_DOWN
            else -> null
        }?.let { GlassesEvent.Gesture(it, source) }

    /** A typed sys event (`DriverHooks.Listener.sysEvent`): only [HOLD] from an [Arm] source is a [GlassesEvent]. */
    fun sysEvent(
        type: Int,
        source: Int?,
    ): GlassesEvent.LongPress? =
        if (type == HOLD) Arm.entries.firstOrNull { it.source == source }?.let { GlassesEvent.LongPress(it) } else null
}
