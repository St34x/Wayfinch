// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.glasses.page.ImageBox
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageRect
import app.hudcompanion.glasses.page.TextBox
import app.hudcompanion.hud.text.textWidth
import app.hudcompanion.uitokens.generated.Hud
import app.hudcompanion.uitokens.generated.Shape
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Stroke

/**
 * The boxes of the copy of the glasses screen in lens pixels (576 x 288), each with its reference screenshot of
 * the operator's design references (R07 ... R45 are their names) and its sizes from the HUD tokens:
 * - left part 3/8 of the width (R07: the status side is ~38 %; R45, the vendor Watchface card of the left part, has
 *   the same shape, 0.73 against 0.75); its four corners (date, battery, weather, unread count) are [CopyCorners];
 *   [HOURS] over [MINUTES] centred in the left part (R07: the digit pair is 0.19 of the width, R11 frame 1 0.21, R45
 *   0.51 of the left part = 0.19), the block's centre at 0.482 of the height (R45 measured: 139 of 288);
 * - [CARD] the widget card (R08: thin rounded outline, `stroke.hud.frame`, `shape.hud.frame`; 0.40-0.98 of the width,
 *   0.05-0.99 of the height) with the widget texts in [WIDGETS] (R11: smooth font, left aligned);
 * - [BAND] the Even AI Listening band (R15, measured on the render: 0.62-0.88 of the height to the right edge, a
 *   border ~3x the card's, `stroke.hud.max`, radius ~15 % of its height, `shape.hud.max`; R15 leaves the first minutes
 *   digit whole and covers the lower part of the second, so the band starts in the gap after the first minutes digit
 *   and cuts no digit in its middle), its title centred ([title]) and the waveform glyph centred on its lower edge
 *   ([WAVE], [waveTile]). Nothing under the band shows through it (R15 measured: the card's edge line stops at the
 *   band's top border and goes on under its bottom border, no green inside).
 */
internal object CopyLayout {
    private const val W = Hud.Canvas.W_PX
    private const val H = Hud.Canvas.H_PX
    private const val INSET = Space.Hud.M_PX
    const val LEFT_W: Int = W * LEFT_EIGHTHS / EIGHTHS
    private const val CELL = Size.Hud.ICON_CELL_PX
    private val ONE_LINE = maxOf(Hud.Text.LINE_PITCH_PX + Size.Hud.TEXT_BOX_EXTRA_PX, Size.Hud.TEXT_BOX_MIN_H_PX)
    private val CLOCK_X = (LEFT_W - DotDigits.PAIR_WIDTH_PX) / 2
    private val CLOCK_Y = H * CLOCK_CENTRE / PER_MILLE - (2 * DotDigits.HEIGHT_PX + Space.Hud.TILE_GAP_PX) / 2
    private val MINUTES_Y = CLOCK_Y + DotDigits.HEIGHT_PX + Space.Hud.TILE_GAP_PX
    private val CARD_X = LEFT_W + Space.Hud.L_PX
    private val CARD_RECT = PageRect(CARD_X, Space.Hud.L_PX, W - CARD_X - INSET, H - Space.Hud.L_PX - Space.Hud.S_PX)
    private val BAND_X = CLOCK_X + DotDigits.DIGIT_WIDTH_PX
    private val BAND_RECT = PageRect(BAND_X, H * BAND_TOP / PERCENT, W - INSET - BAND_X, BAND_H)
    private val WAVE_W = WAVE_ROWS.first().length * CELL
    private val WAVE_H = WAVE_ROWS.size * CELL

    val HOURS = ImageBox("hours", PageRect(CLOCK_X, CLOCK_Y, DotDigits.PAIR_WIDTH_PX, DotDigits.HEIGHT_PX))
    val MINUTES = ImageBox("minutes", PageRect(CLOCK_X, MINUTES_Y, DotDigits.PAIR_WIDTH_PX, DotDigits.HEIGHT_PX))
    val CARD = ImageBox("card", CARD_RECT)
    val WIDGETS =
        TextBox(
            "widgets",
            PageRect(CARD_X + INSET, CARD_RECT.y + INSET, CARD_RECT.width - 2 * INSET, CARD_RECT.height - 2 * INSET),
        )
    val BAND = ImageBox("band", BAND_RECT)
    val WAVE =
        ImageBox(
            "wave",
            PageRect(
                BAND_RECT.x + (BAND_RECT.width - WAVE_W) / 2,
                BAND_RECT.y + BAND_RECT.height - Stroke.Hud.MAX_PX - Space.Hud.XS_PX - WAVE_H,
                WAVE_W,
                WAVE_H,
            ),
        )

    /** The widget card outline (R08). */
    fun cardTile(): PageImage =
        CopyDrawing.outline(CARD_RECT.width, CARD_RECT.height, Stroke.Hud.FRAME_PX, Shape.Hud.FRAME_PX)

    /** The Even AI band outline (R15). */
    fun bandTile(): PageImage =
        CopyDrawing.outline(BAND_RECT.width, BAND_RECT.height, Stroke.Hud.MAX_PX, Shape.Hud.MAX_PX)

    /** The waveform glyph under the band title (R15: thin bars, tallest in the middle). */
    fun waveTile(): PageImage = CopyDrawing.glyph(WAVE_ROWS, CELL)

    /**
     * The one-line title box of the band, centred on the band by the firmware glyph widths of [text] (`hud` text
     * widths); it reaches to the band's inner right edge so the phone font never wraps it.
     */
    fun title(text: String): TextBox {
        val inner = BAND_RECT.width - 2 * Stroke.Hud.MAX_PX
        val wide = (textWidth(text) + 2 * Size.Hud.TEXT_BOX_PAD_PX).coerceAtMost(inner)
        val x = BAND_RECT.x + (BAND_RECT.width - wide) / 2
        val right = BAND_RECT.x + BAND_RECT.width - Stroke.Hud.MAX_PX
        return TextBox("ai-title", PageRect(x, BAND_RECT.y + Stroke.Hud.MAX_PX, right - x, ONE_LINE))
    }

    /** Band height: its border twice, the title line, the waveform and the gap under it. */
    private val BAND_H: Int get() = 2 * Stroke.Hud.MAX_PX + ONE_LINE + WAVE_ROWS.size * CELL + Space.Hud.XS_PX
}

/** The waveform (new glyph of this task, UI-3: the kit has none): seven bars, one cell apart, tallest in the middle. */
private val WAVE_ROWS: List<String> =
    listOf(
        "......#......",
        "......#......",
        "....#.#.#....",
        "..#.#.#.#.#..",
        "#.#.#.#.#.#.#",
        "#.#.#.#.#.#.#",
        "#.#.#.#.#.#.#",
        "..#.#.#.#.#..",
        "....#.#.#....",
        "......#......",
        "......#......",
    )

private const val LEFT_EIGHTHS = 3
private const val EIGHTHS = 8
private const val PERCENT = 100
private const val BAND_TOP = 62

/** R45: the clock block's centre at 139 of 288 = 0.482 of the height. */
private const val CLOCK_CENTRE = 482
private const val PER_MILLE = 1000
