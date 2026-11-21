// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import app.hudcompanion.uitokens.generated.Size

/**
 * The glasses tile of Home (PS-21 round 7, T1.383a, `10-phone-screens.md` 7.2): a [HomeTile] with the 24 dp glasses
 * glyph over the one-line state (`label`, 4 below it) and the battery text lines (`label`, end-aligned, one per line,
 * centred as a block) as its right-side value text; the whole tile one button. The layout rules (stacked while the
 * state and the widest line fit side by side and, in a half row, the lines fit [KitGeometry.tileMinHeightPx]; else, and
 * with no battery line, the flow layout: glyph beside the state, the battery items below) are the template's. Screen
 * readers hear one label ([show]); the parts are not announced twice.
 */
public class StatusCard(
    context: Context,
    style: KitStyle,
) : HomeTile(context, style, GlyphView(context, style, KitGlyph.EYEGLASSES), false) {
    override val stackedWithoutValues: Boolean = false

    /** One battery line: the visible [text], the [spoken] form and [low] (the `critical` colour, nothing else). */
    public class Line(
        public val text: CharSequence,
        public val spoken: CharSequence,
        public val low: Boolean,
    )

    /**
     * The words of the tile: the spoken [title] and the one [state] line. No reason line under it (T1.263b r2,
     * operator 2026-11-09: no notices on Home); a state that needs the user names itself in [state].
     */
    public class Words(
        public val title: CharSequence,
        public val state: CharSequence,
    )

    /** The one visible text line of the tile: the state. */
    public val stateView: TextView
        get() = lineView

    /** Shows the [words] and the battery [lines]; the spoken label: title, state, lines, joined by [separator]. */
    public fun show(
        words: Words,
        lines: List<Line>,
        separator: CharSequence,
    ) {
        lineView.text = words.state
        showValues(lines.map { Value(it.text, it.low) })
        val spoken = listOf(words.title, words.state) + lines.map { it.spoken }
        contentDescription = spoken.joinToString(separator)
    }

    public companion object {
        /** The columns of the Home tile grid in the half-row mode: the glasses tile and the plugin tiles. */
        public const val COLUMNS: Int = KitGeometry.HOME_COLUMNS

        /**
         * The one-column mode of Home ([KitGeometry.oneColumn]): font scale >= 150 % or a half column of the
         * [contentWidthDp] under 156 dp.
         */
        public fun oneColumn(
            contentWidthDp: Int,
            fontScalePercent: Int,
        ): Boolean = KitGeometry.oneColumn(contentWidthDp, fontScalePercent)
    }
}

/**
 * The preview of the glasses screen on Home (PS-21 round 6, T1.383a): full width, 576:288, no caption, no chip; one
 * image for screen readers ([show] names it on or off). No card of its own (T1.263b): it lies in the Home mirror zone
 * ([MirrorZone]), where the Home mirror lies flat with no frame. With no page drawn by the phone (T1.263) it shows
 * the 48 dp glasses glyph in [MirrorZone.offInk], centred (5.1:1 dark, 4.7:1 light on the zone).
 */
public class GlassesPreview(
    context: Context,
    style: KitStyle,
) : FrameLayout(context) {
    /** True while the preview reads "on" (G5, G5L). */
    public var on: Boolean = false
        private set

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        val ink = MirrorZone.offInk(style.night)
        val glyph = GlyphView(context, style, KitGlyph.EYEGLASSES, ink, Size.Phone.ICON_L_DP)
        addView(glyph, LayoutParams(WRAP, WRAP, Gravity.CENTER))
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        val height = MeasureSpec.getSize(widthMeasureSpec) / ASPECT
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }

    /** Shows the screen [on] or off, described by [description]. */
    public fun show(
        on: Boolean,
        description: CharSequence,
    ) {
        this.on = on
        contentDescription = description
    }

    private companion object {
        /** 576 : 288, the glasses' screen. */
        const val ASPECT = 2
    }
}
