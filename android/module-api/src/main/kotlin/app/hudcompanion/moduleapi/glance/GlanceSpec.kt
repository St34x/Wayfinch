// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.glance

/** How much of a face slot a glance fills: an icon only, or an icon and up to [MAX_GLANCE_TEXT] characters. */
public enum class GlanceClass { GLYPH, SHORT }

/** Fastest a glance may be published (seconds); a pack may make a slot slower, never faster. */
public const val MIN_GLANCE_INTERVAL_S: Int = 30

/**
 * One tiny live value a module declares it will publish for a face slot (the `glances` of the manifest). [kind] is
 * `<module-id>.<name>`; the core owns `battery.*` and `link.*`. [nameKey] is the string-resource key of the name the
 * slot picker shows. [minIntervalS] is the shortest time between two values, at least [MIN_GLANCE_INTERVAL_S] and, for
 * a periodic module, at least its `refreshS`. The defaults ask for the least: an icon only, at the fastest rate.
 */
public data class GlanceSpec(
    public val kind: String,
    public val glanceClass: GlanceClass = GlanceClass.GLYPH,
    public val nameKey: String,
    public val minIntervalS: Int = MIN_GLANCE_INTERVAL_S,
)
