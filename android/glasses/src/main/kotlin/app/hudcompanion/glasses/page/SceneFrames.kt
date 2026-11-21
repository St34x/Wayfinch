// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SceneElement
import app.hudcompanion.g2driver.sgcs.SceneFrame

/**
 * The scene frames [G2Page] hands the driver. A structural frame lists every box of the page: the driver skips an
 * `unchanged` element, paints an `added` or `changed` one, and rebuilds the page at most once for the whole frame. A
 * content frame lists ONE box on its declared geometry as `changed`, which the driver applies in place (an update of
 * the text, a re-upload of the tile) and never as a rebuild.
 */
internal object SceneFrames {
    private const val APP_ID = "page"
    private const val TEXT = "text"
    private const val IMAGE = "image"
    private const val ADDED = "added"
    private const val CHANGED = "changed"
    private const val UNCHANGED = "unchanged"

    /** G2Text's empty-line text: zero width, but not blank, so the driver builds the page for it. */
    const val EMPTY_TEXT = "\u200B"

    private data class Box(
        val id: String,
        val type: String,
        val rect: PageRect,
        val border: Int,
        val radius: Int,
    ) {
        fun scene(
            change: String,
            text: String?,
            data: String?,
        ) = SceneElement(id, type, rect.x, rect.y, rect.width, rect.height, text, data, border, radius, change, "")
    }

    private fun PageLayout.boxes(): List<Box> =
        texts.map { Box(it.id, TEXT, it.rect, it.borderWidth, it.borderRadius) } +
            images.map { Box(it.id, IMAGE, it.rect, 0, 0) }

    /**
     * The frame that takes the page from [old] (null: nothing yet) to [layout]. Added and changed boxes are painted
     * with what [content] holds for them (the declared blank when nothing). A relayout that paints nothing only drops
     * boxes, which leaves the driver's page down until the next content write: it then re-sends the kept text boxes
     * (the kept tiles when the page has no text box), so the page comes back from the same frame.
     */
    fun structural(
        layout: PageLayout,
        old: PageLayout?,
        content: PageContent,
        epoch: Int,
    ): SceneFrame {
        val oldBoxes = old?.boxes().orEmpty().associateBy { it.id }
        val boxes = layout.boxes()
        val changes = boxes.map { box -> changeOf(oldBoxes[box.id], box) }
        val resend = old != null && changes.all { it == UNCHANGED }
        val resendType = if (layout.texts.isNotEmpty()) TEXT else IMAGE
        val elements =
            boxes.zip(changes).map { (box, change) ->
                val shown = if (resend && box.type == resendType) CHANGED else change
                if (box.type == TEXT) {
                    box.scene(shown, content.text(box.id) ?: EMPTY_TEXT, null)
                } else {
                    box.scene(shown, null, content.image(box.id) ?: BLANK_TILE_BASE64)
                }
            }
        // An id that changes type is removed and painted in one frame; the driver removes it before the paint.
        val types = boxes.associate { it.id to it.type }
        val removed = oldBoxes.values.filter { types[it.id] != it.type }.map { it.id }
        return SceneFrame(APP_ID, epoch, false, elements, removed)
    }

    private fun changeOf(
        old: Box?,
        box: Box,
    ) = when (old) {
        null -> ADDED
        box -> UNCHANGED
        else -> CHANGED
    }

    /** One text box rewritten in place with [text]. */
    fun text(
        box: TextBox,
        text: String,
        epoch: Int,
    ): SceneFrame {
        val element = Box(box.id, TEXT, box.rect, box.borderWidth, box.borderRadius).scene(CHANGED, text, null)
        return one(element, epoch)
    }

    /** One tile re-uploaded in place with [data] (a base64 BMP of exactly the box size). */
    fun image(
        box: ImageBox,
        data: String,
        epoch: Int,
    ): SceneFrame = one(Box(box.id, IMAGE, box.rect, 0, 0).scene(CHANGED, null, data), epoch)

    private fun one(
        element: SceneElement,
        epoch: Int,
    ) = SceneFrame(APP_ID, epoch, false, listOf(element), emptyList())
}
