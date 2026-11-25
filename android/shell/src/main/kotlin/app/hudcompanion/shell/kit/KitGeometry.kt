// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Component
import app.hudcompanion.uitokens.generated.Elevation
import app.hudcompanion.uitokens.generated.FontScale
import app.hudcompanion.uitokens.generated.Motion
import app.hudcompanion.uitokens.generated.Radius
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Stroke
import app.hudcompanion.uitokens.generated.Type

/**
 * The sizes of the component kit (T1.379a, `10-phone-screens.md` section 2), in dp, read from the token constants and
 * nowhere else. Android-free, so a JVM test pins every number the views then draw. The switch's 52 x 32 track and
 * 24 / 16 thumbs are the `component.switch` tokens, pinned by `KitGeometryTest`.
 */
internal object KitGeometry {
    const val APP_BAR_DP: Int = Component.Bar.TOP_HEIGHT_DP

    /** The shell's bottom bar (PS-20, T1.382b), above the navigation inset; its cells share the width equally. */
    const val BOTTOM_BAR_DP: Int = Component.Bar.BOTTOM_HEIGHT_DP
    const val CARD_PADDING_DP: Int = Component.Card.PADDING_DP
    const val CARD_RADIUS_DP: Int = Component.Card.RADIUS_DP
    const val SCREEN_MARGIN_DP: Int = Space.Phone.MARGIN_DP
    const val ICON_DP: Int = Size.Phone.ICON_DP
    const val BACK_BUTTON_DP: Int = Size.TOUCH_MIN_DP

    /** The back button sits 4 dp from the left edge (x 4..52, glyph at 16..40); the title follows at x 56. */
    const val BACK_INSET_DP: Int = Space.Phone.XS_DP

    /** The title's end margin: 16 dp from the edge, or none when the bar's action button stands there (4 dp inset). */
    fun titleEndDp(hasAction: Boolean): Int = if (hasAction) 0 else SCREEN_MARGIN_DP

    const val SWITCH_TRACK_W_DP: Int = Component.Switch.TRACK_W_DP
    const val SWITCH_TRACK_H_DP: Int = Component.Switch.TRACK_H_DP
    const val SWITCH_THUMB_ON_DP: Int = Component.Switch.THUMB_ON_DP
    const val SWITCH_THUMB_OFF_DP: Int = Component.Switch.THUMB_OFF_DP

    /**
     * Where the [KitSwitch] thumb is centred along a track [widthPx] x [heightPx]: one radius in from the end of the
     * track when on (the left in right-to-left), one radius in from the start when off.
     */
    fun switchThumbCenterX(
        widthPx: Float,
        heightPx: Float,
        on: Boolean,
        rtl: Boolean,
    ): Float = if (on != rtl) widthPx - heightPx / 2 else heightPx / 2

    /** Gap between two blocks; the first block sits the same distance below the app bar. */
    const val BETWEEN_GROUPS_DP: Int = Space.BETWEEN_GROUPS_DP
    const val SECTION_ABOVE_DP: Int = Space.Phone.L_DP
    const val SECTION_BELOW_DP: Int = Space.GROUP_DP
    const val ICON_GAP_DP: Int = Space.ICON_GAP_DP

    /** Gap between the leading icon and the text: the row's 16 dp side padding (x 56 to x 72). */
    const val TEXT_START_GAP_DP: Int = Component.ListRow.PADDING_X_DP

    fun rowMinHeightDp(hasSummary: Boolean): Int =
        if (hasSummary) Component.ListRow.MIN_HEIGHT_TWO_LINES_DP else Component.ListRow.MIN_HEIGHT_DP

    /** The bar is flat at rest and raised once content has scrolled under it. */
    fun barRaised(scrollY: Int): Boolean = scrollY > 0

    /** The columns of the Home tile grid in the half-row mode (the glasses tile and every plugin tile, PS-21 7.2). */
    const val HOME_COLUMNS: Int = 2

    /**
     * A Home tile in a half row (PS-21 7.2, the Brightness-tile size, T1.383a) is at least (width - gap) / 2 high:
     * 186 -> 89 at 412 dp, 160 -> 76 at 360 dp; larger text grows it.
     */
    fun tileMinHeightPx(
        widthPx: Int,
        gapPx: Int,
    ): Int = (widthPx - gapPx) / 2

    /**
     * The one template of every Home tile, the glasses tile ([StatusCard]) and every plugin tile ([PluginTile]): the
     * content block (glyph, [TILE_TEXT_GAP_DP], one text line) sits [TILE_SIDE_DP] from the start edge and
     * [TILE_VERTICAL_DP] from the top and bottom edges, centred between them. Both tiles read these three numbers.
     */
    const val TILE_SIDE_DP: Int = Space.Phone.SM_DP
    const val TILE_VERTICAL_DP: Int = Space.GROUP_DP
    const val TILE_TEXT_GAP_DP: Int = Space.TEXT_GAP_DP

    /** A full-width Home tile (one-column mode) is at least one touch target high. */
    const val TILE_FULL_MIN_DP: Int = Size.TOUCH_MIN_DP

    /** A Home grid column under this width turns the grid into one column (design system 2.7, PS-21 7.2). */
    const val COLUMN_MIN_DP: Int = 156

    /**
     * The one-column mode of Home (PS-21 7.2, UX-APP-124/126): from font scale 150 % (`font_scale.phone.stack`) or
     * when a half column of the [contentWidthDp] (minus the 8 gap) is under [COLUMN_MIN_DP]: 412 -> 186 and 360 ->
     * 160 keep two columns, 320 -> 140 is one column.
     */
    fun oneColumn(
        contentWidthDp: Int,
        fontScalePercent: Int,
    ): Boolean =
        fontScalePercent >= FontScale.Phone.STACK_PERCENT || (contentWidthDp - Space.GROUP_DP) / 2 < COLUMN_MIN_DP

    /**
     * The glasses tile keeps its split layout (PS-21 7.2) while the start column, the 8 gap and the widest battery
     * line ([neededWidthPx]) fit the [innerWidthPx] and the content ([contentHeightPx]) fits [heightLimitPx] (the
     * half-row height; [Int.MAX_VALUE] in the one-column mode, where the tile grows); otherwise the flow layout.
     */
    fun tileSplitFits(
        innerWidthPx: Int,
        neededWidthPx: Int,
        contentHeightPx: Int,
        heightLimitPx: Int,
    ): Boolean = neededWidthPx <= innerWidthPx && contentHeightPx <= heightLimitPx

    /**
     * The row of each item in a flowing line ([widthsPx], [gapPx] apart, wrapping at [maxWidthPx]): an item that does
     * not fit after another starts the next row; a single item wider than the line keeps a row of its own.
     */
    fun flowRows(
        widthsPx: List<Int>,
        gapPx: Int,
        maxWidthPx: Int,
    ): List<Int> {
        var row = 0
        var x = 0
        return widthsPx.map { width ->
            if (x > 0 && x + gapPx + width > maxWidthPx) {
                row += 1
                x = 0
            }
            x += if (x > 0) gapPx + width else width
            row
        }
    }

    /** A row title ends with an ellipsis after this many lines (design system 2.7, font scale 200 %). */
    const val ROW_TITLE_LINES: Int = 2

    /** A row's trailing value takes at most half the row; the rest is the title's (QA T1.379a finding 2). */
    const val ROW_VALUE_MAX_SHARE: Float = 0.5f

    // T1.379b, round 1: buttons, text field, action area, progress (PS section 2)
    const val BUTTON_DP: Int = Component.Button.HEIGHT_DP
    const val BUTTON_PADDING_X_DP: Int = Component.Button.PADDING_X_DP
    const val BUTTON_RADIUS_DP: Int = Component.Button.RADIUS_DP

    /** The radius of a button inside a card or a dialog: one step below the screen's. */
    const val BUTTON_RADIUS_NESTED_DP: Int = Component.Button.RADIUS_IN_CONTAINER_DP
    const val BUTTON_GAP_DP: Int = Space.GROUP_DP
    const val FIELD_MIN_DP: Int = Component.TextField.MIN_HEIGHT_DP
    const val FIELD_RADIUS_DP: Int = Component.TextField.RADIUS_DP
    const val FIELD_SIDE_DP: Int = Component.ListRow.PADDING_X_DP
    const val ERROR_GAP_DP: Int = Space.TEXT_GAP_DP
    const val PROGRESS_DP: Int = Stroke.Phone.THICK_DP
    const val ACTION_AREA_PADDING_DP: Int = Space.CARD_DP

    // T1.379b, round 2: banners, snackbar, dialog
    const val BANNER_ICON_DP: Int = Size.Phone.ICON_DP
    const val BANNER_RADIUS_DP: Int = Radius.CONTAINER_DP
    const val TEXT_GAP_DP: Int = Space.TEXT_GAP_DP
    const val SNACKBAR_MIN_DP: Int = Size.TOUCH_MIN_DP
    const val SNACKBAR_MS: Int = Motion.Phone.SNACKBAR_MS

    // the bottom sheet (DS-25; Component.Dialog tokens, the modal-sheet elevation): edge to edge, no side margin
    const val SHEET_PADDING_DP: Int = Component.Dialog.PADDING_DP
    const val SHEET_RADIUS_DP: Int = Component.Dialog.RADIUS_DP
    const val SHEET_ELEVATION_DP: Int = Elevation.Phone.SHEET_DP
    const val SHEET_TO_ACTIONS_DP: Int = Space.DIALOG_DP

    // The empty state (heading, grey line): room above and below, the gap between the two lines, the two type sizes
    const val EMPTY_ROOM_DP: Int = Space.HERO_DP
    const val EMPTY_GAP_DP: Int = Space.GROUP_DP
    const val EMPTY_TITLE_SP: Int = Type.Phone.TITLE_SP
    const val EMPTY_TITLE_LINE_SP: Int = Type.Phone.TITLE_LINE_SP
    const val EMPTY_BODY_SP: Int = Type.Phone.BODY_SP
    const val EMPTY_BODY_LINE_SP: Int = Type.Phone.BODY_LINE_SP

    /**
     * An action banner is at least 164 dp high (PS 7.1): card padding, title line, text gap, two body lines, 16 to the
     * button row, a 48 dp button, card padding. The line heights are sp, summed here at font scale 1; at a larger
     * scale the layout is taller than this minimum anyway.
     */
    const val ACTION_BANNER_MIN_DP: Int =
        Space.CARD_DP + Type.Phone.BODY_LINE_SP + Space.TEXT_GAP_DP + 2 * Type.Phone.LABEL_LINE_SP +
            Space.BETWEEN_GROUPS_DP + Component.Button.HEIGHT_DP + Space.CARD_DP

    /**
     * The agent chip (design system 5.1, mockup v2): a chip-high pill (`size.phone.chip_h`, fully round) with the chip
     * side padding, centred in a 48 dp band; the picked name in `label`, the neighbours peeking 16 dp in `caption`; the
     * open strip takes the chip's place in the same band (the chip loop of 2026-11-22).
     */
    const val AGENT_PILL_DP: Int = Size.Phone.CHIP_H_DP
    const val AGENT_PILL_SIDE_DP: Int = Component.Chip.PADDING_X_DP

    /**
     * The open strip's glass pill is the [AGENT_PILL_DP] name fill plus [AGENT_FILL_GAP_DP] on each side (row P-CH,
     * the operator's word of 2026-11-23: the fill touched the glass's edges); the band stays 48 dp, the closed chip
     * (no fill) stays [AGENT_PILL_DP]. The gap is `space.phone.xs` (4 dp) as [BACK_INSET_DP], the inset of a filled
     * control inside its container, already is: a second read of the token would grow the ui-literals ratchet of
     * this file, which new code never may; `KitAgentGlassTest` pins the two to the token.
     */
    const val AGENT_FILL_GAP_DP: Int = BACK_INSET_DP
    const val AGENT_GLASS_DP: Int = AGENT_PILL_DP + AGENT_FILL_GAP_DP + AGENT_FILL_GAP_DP
    const val AGENT_PEEK_DP: Int = Space.Phone.M_DP
    const val AGENT_EDGE_DP: Int = Stroke.Phone.HAIRLINE_DP
    const val AGENT_NAME_SP: Int = Type.Phone.LABEL_SP
    const val AGENT_NAME_LINE_SP: Int = Type.Phone.LABEL_LINE_SP
    const val AGENT_PEEK_SP: Int = Type.Phone.CAPTION_SP
    const val AGENT_PEEK_LINE_SP: Int = Type.Phone.CAPTION_LINE_SP

    // DS-FAN: the angle fan (design settings-subpages section 4); FanDp, the painter and the pixel glyph box read these
    const val ICON_L_DP: Int = Size.Phone.ICON_L_DP
    const val FAN_PIVOT_GAP_DP: Int = Space.Phone.XS_DP
    const val FAN_VALUE_ROOM_DP: Int = Space.Phone.XXL_DP + Space.Phone.S_DP
    const val FAN_VALUE_OUT_DP: Int = Space.Phone.XL_DP + Space.Phone.XS_DP
    const val FAN_TICK_DP: Int = Space.Phone.S_DP
    const val FAN_LABEL_IN_DP: Int = Space.Phone.L_DP
    const val FAN_LINE_DP: Int = Stroke.Phone.MEDIUM_DP
    const val FAN_HAIRLINE_DP: Int = Stroke.Phone.HAIRLINE_DP
    const val FAN_ANGLE_LINE_DP: Float = 1.5f // ui-literal-ok: operator 2026-11-18, between stroke 1 and 2 dp
    const val FAN_HANDLE_W_DP: Int = Size.Phone.ICON_DP
    const val FAN_HANDLE_H_DP: Int = Size.Phone.CHIP_H_DP
    const val FAN_HANDLE_ICON_DP: Int = Size.Phone.ICON_S_DP
    const val FAN_HANDLE_RADIUS_DP: Int = Radius.NESTED_DP
    const val FAN_TARGET_DP: Int = Size.Phone.TOUCH_MIN_DP
    const val FAN_CALLOUT_INSET_DP: Int = Space.Phone.XS_DP
    const val FAN_CALLOUT_LIFT_DP: Int = Space.Phone.XS_DP - Stroke.Phone.HAIRLINE_DP
    const val FAN_LABEL_SP: Int = Type.Phone.CAPTION_SP
    const val FAN_LABEL_LINE_SP: Int = Type.Phone.CAPTION_LINE_SP
    const val FAN_VALUE_SP: Int = Type.Phone.TITLE_SP
    const val FAN_VALUE_LINE_SP: Int = Type.Phone.TITLE_LINE_SP
}
