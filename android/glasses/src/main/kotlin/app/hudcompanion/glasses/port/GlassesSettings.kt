// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

/**
 * The display settings of the glasses as they last reported them (T1.462): [level] the brightness level on the
 * firmware's scale (the read-back of the survey says 100 on a 0..100 scale; the app maps it with its
 * `glasses.brightness_max` setting), [auto] auto brightness, [height] 0..12, [distance] 0..2, [silent] the firmware's
 * silent mode, [headUp] the head-up switch (lifting the head opens the firmware dashboard), [headUpAngle] its angle in
 * degrees and [unread] the glasses' own unread notification count (settings tag 19, NOTIF-COUNT). Null = not reported
 * on this link yet. Raw values: nothing here clamps or guesses.
 */
public data class GlassesSettings(
    val level: Int? = null,
    val auto: Boolean? = null,
    val height: Int? = null,
    val distance: Int? = null,
    val silent: Boolean? = null,
    val headUp: Boolean? = null,
    val headUpAngle: Int? = null,
    val unread: Int? = null,
) {
    /** These settings with every value [next] reports replacing the old one (a silent push carries [silent] only). */
    public fun merged(next: GlassesSettings): GlassesSettings =
        GlassesSettings(
            level = next.level ?: level,
            auto = next.auto ?: auto,
            height = next.height ?: height,
            distance = next.distance ?: distance,
            silent = next.silent ?: silent,
            headUp = next.headUp ?: headUp,
            headUpAngle = next.headUpAngle ?: headUpAngle,
            unread = next.unread ?: unread,
        )

    public companion object {
        /** Nothing reported: before the first read reply of a link and after it went down. */
        public val UNKNOWN: GlassesSettings = GlassesSettings()
    }
}
