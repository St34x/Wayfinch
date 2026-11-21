// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.fake

import app.hudcompanion.moduleapi.widget.CardView
import app.hudcompanion.moduleapi.widget.FullView
import app.hudcompanion.moduleapi.widget.Widget

/** A widget with fixed rows that records the card heights it was asked for; enough to test a host or a page. */
public class FakeWidget(
    private val cardRows: List<String> = emptyList(),
    private val fullRows: List<String> = emptyList(),
) : Widget {
    private val asked = mutableListOf<Int>()

    /** The `lines` of every [card] call, in order. */
    public val cardCalls: List<Int> get() = asked.toList()

    override fun card(lines: Int): CardView {
        asked += lines
        return CardView(cardRows)
    }

    override fun full(): FullView = FullView(fullRows)
}
