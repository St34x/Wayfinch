// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.glance

/** The closed list of icons a glance may name; the face draws them from its glyph set. */
public enum class GlyphId(
    public val wire: String,
) {
    CLOUD("cloud"),
    SUN("sun"),
    RAIN("rain"),
    SNOW("snow"),
    FOG("fog"),
    STORM("storm"),
    MOON("moon"),
    BELL("bell"),
    BATTERY_0("battery-0"),
    BATTERY_1("battery-1"),
    BATTERY_2("battery-2"),
    BATTERY_3("battery-3"),
    BATTERY_4("battery-4"),
    CHARGING("charging"),
    ALARM("alarm"),
    LIST("list"),
    LINK_ON("link-on"),
    LINK_WAIT("link-wait"),
    LINK_OFF("link-off"),
    PHONE("phone"),
}

/** The most characters a glance text may have. */
public const val MAX_GLANCE_TEXT: Int = 5

/** The only characters a glance text may use: digits, `%`, `:`, `-`, `+`, `c` and `F`. */
public const val GLANCE_CHARSET: String = "0123456789%:-+cF"

/** What a slot shows instead of a text that is not allowed (the module is wrong, not the pack). */
public const val GLANCE_TEXT_FALLBACK: String = "--"

/**
 * The value of one glance: an icon and, for a [GlanceClass.SHORT] slot, a short text. A value is data, never an error:
 * a text that is empty, longer than [MAX_GLANCE_TEXT] or outside [GLANCE_CHARSET] is accepted here and shown as
 * [GLANCE_TEXT_FALLBACK] ([shownText]).
 */
public data class GlanceValue(
    public val glyph: GlyphId,
    public val text: String? = null,
) {
    /** True when [text] may be drawn as it is: 1 to [MAX_GLANCE_TEXT] characters, all in [GLANCE_CHARSET]. */
    public fun textAllowed(): Boolean =
        text != null && text.length in 1..MAX_GLANCE_TEXT && text.all { it in GLANCE_CHARSET }

    /** The text to draw: null (icon only), [text] when allowed, else [GLANCE_TEXT_FALLBACK]. */
    public fun shownText(): String? =
        when {
            text == null -> null
            textAllowed() -> text
            else -> GLANCE_TEXT_FALLBACK
        }
}
