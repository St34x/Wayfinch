// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

/**
 * The colours of the Home mirror zone (T1.263b round 2, operator 2026-11-09 evening, `10-phone-screens.md` 7.2): a
 * full-width band one step darker than `background` from the top of the page down to just above the quick row, the
 * glasses screen lying flat in it with no frame (operator 2026-11-14/15), its unlit pixels the band itself.
 * Android-free (token roles only), so the JVM tests measure the very colours the screen draws.
 */
public object MirrorZone {
    /**
     * The band and the glasses' black: dark `surface_well` #1C1D1F (1.09:1 under the page), light `surface_variant`
     * #E0E0E0 (1.14:1 under the page; the light `surface_well` is white, lighter than the page).
     */
    public fun fill(night: Boolean): Int = pick(night, Role.SURFACE_WELL, Role.SURFACE_VARIANT)

    /**
     * The display-off ink and the no-page glasses glyph: dark `outline` (5.08:1 on the band), light `muted` (4.69:1;
     * the light `outline` is 2.99:1 there, under 3:1).
     */
    public fun offInk(night: Boolean): Int = pick(night, Role.OUTLINE, Role.MUTED)

    private fun pick(
        night: Boolean,
        dark: Role,
        light: Role,
    ): Int = KitColours.of(if (night) dark else light, night)
}
