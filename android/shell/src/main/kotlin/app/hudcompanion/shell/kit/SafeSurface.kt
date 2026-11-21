// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Reserved

/**
 * The reserved safe-surface palette (design system 10.3): fixed in every theme, so no theme key names it, and only the
 * light or dark mode picks the variant. This is the one kit file that reads it (the source gate allows the reserved
 * roles in a file named `SafeSurface.kt` only); a view that sits on a safe surface asks here, never the theme.
 */
internal object SafeColours {
    /** The fill of a safe surface. */
    fun surface(night: Boolean): Int = (if (night) Reserved.Safe.SURFACE_DARK else Reserved.Safe.SURFACE_LIGHT).toInt()

    /** The text and icon colour on a safe surface. */
    fun onSurface(night: Boolean): Int =
        (if (night) Reserved.Safe.ON_SURFACE_DARK else Reserved.Safe.ON_SURFACE_LIGHT).toInt()

    /** The edge of a control on a safe surface. */
    fun outline(night: Boolean): Int = (if (night) Reserved.Safe.OUTLINE_DARK else Reserved.Safe.OUTLINE_LIGHT).toInt()
}

/** The surface and the text colour of a sheet. */
internal data class SheetLook(
    val surface: Int,
    val text: Int,
)

/** The sheet's colours: the theme's [surface] and [text], or the reserved safe palette when the sheet is [safe]. */
internal fun sheetLook(
    safe: Boolean,
    night: Boolean,
    surface: Int,
    text: Int,
): SheetLook =
    if (safe) {
        SheetLook(SafeColours.surface(night), SafeColours.onSurface(night))
    } else {
        SheetLook(surface, text)
    }
