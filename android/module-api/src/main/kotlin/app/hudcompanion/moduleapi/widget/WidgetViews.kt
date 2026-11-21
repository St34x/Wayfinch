// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.widget

/** The most lines any card shows (the card is a text box of at most 8 lines); a layout may give fewer. */
public const val MAX_CARD_LINES: Int = 8

/** The most rows of a full view the host keeps; the rest is cut, so a module cannot grow the page without bound. */
public const val MAX_FULL_ROWS: Int = 200

/**
 * The card view of a widget: one text row per line of the card. A value is data, never an error: [shown] cuts to the
 * lines the resolved layout gives the card (at most [MAX_CARD_LINES]). Width, sanitising and wrapping are the
 * compositor's; a row here is plain text.
 */
public data class CardView(
    public val rows: List<String>,
) {
    /** The rows to draw in a card of [lines] lines: the first ones, none for a [lines] of 0 or less. */
    public fun shown(lines: Int): List<String> = rows.take(lines.coerceIn(0, MAX_CARD_LINES))
}

/** The full view of a widget: the rows of a full-width page, scrolled by swipe (the page itself is T1.269b). */
public data class FullView(
    public val rows: List<String>,
) {
    /** The rows the page may scroll through: the first [MAX_FULL_ROWS]. */
    public fun shown(): List<String> = rows.take(MAX_FULL_ROWS)
}

/** What a module that declares the `widget` surface supplies; it draws nothing itself, the compositor does. */
public interface Widget {
    /** The card view for a card of [lines] lines (the module may use it to choose what to leave out). */
    public fun card(lines: Int): CardView

    /** The rows of the full-width page. */
    public fun full(): FullView
}
