// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context

/**
 * One section of a settings page, as data (design settings sub-pages 3.2): an optional [header] (a [SectionHeader];
 * the first card of a page may have none), a [Card] of [rows], and an optional [footer] line below it. A page is a
 * [PageFrame] plus a list of these: [PageFrame.addSettings].
 */
public class SettingsSection(
    public val rows: List<ListRow>,
    public val header: CharSequence? = null,
    public val footer: CharSequence? = null,
) {
    init {
        require(rows.isNotEmpty()) { "a settings section has at least one row" }
    }

    /** The card of the rows. */
    internal fun card(
        context: Context,
        style: KitStyle,
    ): Card = Card(context, style).also { card -> rows.forEach { card.addRow(it) } }
}

/**
 * A footer line under a card (PS §2, R38 description lines, R18 hint): the text block of a [SectionHeader] (`label`
 * 14/20 `muted`, x 32: card edge plus card padding), wrapping, with the card padding at its end too, and no heading
 * for TalkBack.
 */
public class SectionFooter(
    context: Context,
    style: KitStyle,
    text: CharSequence,
) : SectionHeader(context, style, text) {
    init {
        isAccessibilityHeading = false
        setPaddingRelative(paddingStart, 0, paddingStart, 0)
    }
}
