// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

/**
 * What the glasses page shows now, as a read-only value for the phone to draw (T1.417): the declared [layout], the text
 * last written to each text box in [texts] (as sent; an empty text is U+200B, a box never written is absent) and the
 * tile last written to each image box in [images] (an absent tile is the declared black). RAM only: it holds agent
 * text, so it is never logged, exported or persisted, and [toString] prints box counts only.
 */
public data class GlassesPicture(
    public val layout: PageLayout,
    public val texts: Map<String, String>,
    public val images: Map<String, PageImage>,
) {
    /** Box counts only: the default data-class form would print every text. */
    override fun toString(): String = "GlassesPicture(texts=${layout.texts.size}, images=${layout.images.size})"

    public companion object {
        private const val WALL_ID = "wall"
        private const val CANVAS_WIDTH = 576
        private const val CANVAS_HEIGHT = 288

        /**
         * The text-wall path: one text box on the whole canvas. The driver's `sendTextWall` draws at x = 0, y = 0,
         * 576 x 288, border 0 (`G2.kt`, `defaultTextX` to `defaultTextHeight`).
         */
        public fun textWall(text: String): GlassesPicture {
            val box = TextBox(WALL_ID, PageRect(0, 0, CANVAS_WIDTH, CANVAS_HEIGHT))
            return GlassesPicture(PageLayout(listOf(box)), mapOf(WALL_ID to text), emptyMap())
        }

        /** A cleared screen: no box, no content. */
        public fun empty(): GlassesPicture = GlassesPicture(PageLayout(emptyList()), emptyMap(), emptyMap())
    }
}
