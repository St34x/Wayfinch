// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

/**
 * What the page last wrote into each box, so a relayout can paint it again: the driver keeps no copy a relayout may
 * rely on (a moved box is recreated blank, a dropped box's container is blanked). Texts are the value as sent
 * (U+200B for an empty text); an image is its base64 BMP and the size of its box.
 */
internal class PageContent {
    private class Tile(
        val size: Pair<Int, Int>,
        val data: String,
        val image: PageImage,
    )

    private val texts = HashMap<String, String>()
    private val tiles = HashMap<String, Tile>()

    /** The text last sent to [id], or null while the box holds its declared blank. */
    fun text(id: String): String? = texts[id]

    /** The BMP last sent to [id], or null while the tile holds its declared blank. */
    fun image(id: String): String? = tiles[id]?.data

    fun putText(
        id: String,
        value: String,
    ) {
        texts[id] = value
    }

    fun putImage(
        box: ImageBox,
        data: String,
        image: PageImage,
    ) {
        tiles[box.id] = Tile(box.rect.width to box.rect.height, data, image.snapshot())
    }

    /** What the page shows now: [layout] with the kept content, copied so a later write cannot reach it. */
    fun snapshot(layout: PageLayout): GlassesPicture =
        GlassesPicture(layout, texts.toMap(), tiles.mapValues { it.value.image })

    /**
     * Forgets what [layout] no longer holds: a dropped id, an id of the other box type, a tile whose size changed (its
     * picture no longer fits). A later box of that id starts blank.
     */
    fun retain(layout: PageLayout) {
        val textIds = layout.texts.map { it.id }.toSet()
        val sizes = layout.images.associate { it.id to (it.rect.width to it.rect.height) }
        texts.keys.retainAll(textIds)
        tiles.entries.removeAll { sizes[it.key] != it.value.size }
    }

    fun clear() {
        texts.clear()
        tiles.clear()
    }
}
