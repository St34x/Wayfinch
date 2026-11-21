// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.widget

/** A widget whose views raise: registering or choosing it must not call them. */
internal class ThrowingWidget : Widget {
    var calls = 0
        private set

    override fun card(lines: Int): CardView {
        calls++
        error("card view failed")
    }

    override fun full(): FullView {
        calls++
        error("full view failed")
    }
}

/** A widget that ignores the height it is asked for and returns [count] rows from both views. */
internal class OversizedWidget(
    private val count: Int,
) : Widget {
    private fun rows() = List(count) { "row $it" }

    override fun card(lines: Int): CardView = CardView(rows())

    override fun full(): FullView = FullView(rows())
}

/** A list that claims [size] elements and builds each one when it is read: a hostile module's view of any length. */
internal class LazyRows(
    override val size: Int,
) : AbstractList<String>() {
    var reads = 0
        private set

    override fun get(index: Int): String {
        reads++
        return "row $index"
    }
}
