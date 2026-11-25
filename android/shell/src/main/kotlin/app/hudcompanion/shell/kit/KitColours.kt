// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Color.Phone
import app.hudcompanion.uitokens.generated.Color.PhoneDark

/** A phone colour role of the kit (`10-phone-screens.md` section 1) with its light and its dark token. */
internal enum class Role(
    val light: Long,
    val dark: Long,
) {
    BACKGROUND(Phone.BACKGROUND, PhoneDark.BACKGROUND),
    SURFACE(Phone.SURFACE, PhoneDark.SURFACE),
    SURFACE_VARIANT(Phone.SURFACE_VARIANT, PhoneDark.SURFACE_VARIANT),
    SURFACE_WELL(Phone.SURFACE_WELL, PhoneDark.SURFACE_WELL),
    ON_SURFACE(Phone.ON_SURFACE, PhoneDark.ON_SURFACE),
    MUTED(Phone.MUTED, PhoneDark.MUTED),
    OUTLINE(Phone.OUTLINE, PhoneDark.OUTLINE),
    OUTLINE_VARIANT(Phone.OUTLINE_VARIANT, PhoneDark.OUTLINE_VARIANT),
    CRITICAL(Phone.CRITICAL, PhoneDark.CRITICAL),
    ACCENT(Phone.ACCENT, PhoneDark.ACCENT),
    ON_ACCENT(Phone.ON_ACCENT, PhoneDark.ON_ACCENT),
    ICON_TINT(Phone.ICON_TINT, PhoneDark.ICON_TINT),

    /** The chat composer's outline at rest (I-118): the field's edge colour, lower in contrast than [OUTLINE]. */
    COMPOSER_OUTLINE(Phone.COMPOSER_OUTLINE, PhoneDark.COMPOSER_OUTLINE),

    /** The chat composer's icons (I-118): the mic, attach, expand and Send, muted against [ICON_TINT]. */
    COMPOSER_ICON(Phone.COMPOSER_ICON, PhoneDark.COMPOSER_ICON),

    /** The fan's zone (DS-FAN): the light theme's yellow `attention`, the dark theme's grey `surface_variant`. */
    FAN_ZONE(Phone.ATTENTION, PhoneDark.SURFACE_VARIANT),
}

/**
 * A [Role] as an ARGB `Int` from the light (`Color.Phone`) or the dark (`Color.PhoneDark`) token set. Android-free, so
 * the JVM tests of the recipes (`buttonLook`, `fieldEdge`) read real colours; [KitStyle] reads its palette here.
 */
internal object KitColours {
    fun of(
        role: Role,
        night: Boolean,
    ): Int = (if (night) role.dark else role.light).toInt()
}
