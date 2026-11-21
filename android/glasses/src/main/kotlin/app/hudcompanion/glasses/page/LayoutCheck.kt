// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

/**
 * The checks [G2Page] runs before any driver call. [ruleViolation] holds the layout rules: box counts and sizes the
 * driver's container pools and the firmware take, the 576 x 288 canvas, plus rules that are our choices (the id
 * pattern, the border ranges, image boxes that do not overlap each other, text boxes that do not share one rect).
 * [imageOverText] is the separate wire check that no image covers a text box, kept apart so it holds even when a layout
 * rule is loosened. [poolOverflow] is the relayout check against the driver's eviction.
 */
internal object LayoutCheck {
    const val CANVAS_WIDTH = 576
    const val CANVAS_HEIGHT = 288

    /**
     * Firmware limit for TEXT containers only (the driver pads lower text boxes to 40 px silently; we refuse them
     * instead). Image boxes have no minimum beyond a positive height: the v1 face tiles are 160 x 24.
     */
    const val MIN_TEXT_HEIGHT = 40
    const val MAX_TEXT_BOXES = 6
    const val MAX_IMAGE_BOXES = 4

    /** Larger image transfers are refused by the firmware (driver note, hardware-verified upstream). */
    const val MAX_IMAGE_WIDTH = 200
    const val MAX_IMAGE_HEIGHT = 100

    /** Ours, not a firmware limit: a text box of the canvas holds far fewer characters, so a longer text is a bug. */
    const val MAX_TEXT_CHARS = 1000

    /** Our limits, not the firmware's: the v1 layouts use 0 (a later frame 2 px, radius 8). */
    const val MAX_BORDER_WIDTH = 5
    const val MAX_BORDER_RADIUS = 16

    /** Our choice, not a driver or firmware limit: short lower-case ids that are safe in logs. */
    private val idPattern = Regex("[a-z][a-z0-9_-]{0,15}")

    private val rules: List<Pair<Refusal, (PageLayout) -> Boolean>> =
        listOf(
            Refusal.EMPTY to { it.texts.isEmpty() && it.images.isEmpty() },
            Refusal.TOO_MANY_TEXT_BOXES to { it.texts.size > MAX_TEXT_BOXES },
            Refusal.TOO_MANY_IMAGE_BOXES to { it.images.size > MAX_IMAGE_BOXES },
            Refusal.BAD_ID to { layout -> layout.ids().any { !idPattern.matches(it) } },
            Refusal.DUPLICATE_ID to { layout -> layout.ids().let { it.toSet().size != it.size } },
            Refusal.OUTSIDE_CANVAS to { layout ->
                layout.texts.any { !it.rect.onCanvas() } || layout.images.any { !it.rect.onCanvas() }
            },
            Refusal.TOO_LOW to { layout -> layout.texts.any { it.rect.height < MIN_TEXT_HEIGHT } },
            Refusal.IMAGE_TOO_LARGE to { layout ->
                layout.images.any { it.rect.width > MAX_IMAGE_WIDTH || it.rect.height > MAX_IMAGE_HEIGHT }
            },
            Refusal.BAD_BORDER to { layout ->
                layout.texts.any { it.borderWidth !in 0..MAX_BORDER_WIDTH || it.borderRadius !in 0..MAX_BORDER_RADIUS }
            },
            // Ours: the driver keys text containers by rect, so two boxes on one rect would share a container.
            Refusal.SAME_TEXT_RECT to { layout -> layout.texts.map { it.rect }.let { it.toSet().size != it.size } },
            // Ours: overlapping tiles have no defined paint order we rely on.
            Refusal.IMAGE_OVER_IMAGE to { layout -> layout.images.anyPair { a, b -> a.rect.overlaps(b.rect) } },
        )

    /** The first layout rule [layout] breaks, or null. */
    fun ruleViolation(layout: PageLayout): Refusal? = rules.firstOrNull { (_, broken) -> broken(layout) }?.first

    /** SAT-DT-89-01: true when an image box shares a positive area with a text box widened by its border. */
    fun imageOverText(layout: PageLayout): Boolean =
        layout.images.any { image -> layout.texts.any { text -> image.rect.overlaps(text.outerRect()) } }

    /**
     * True when the relayout from [old] to [new] would overflow a driver pool (6 text, 4 image containers). The driver
     * paints added and moved boxes before it frees the dropped ones (`G2.applySceneFrame`), and a full pool evicts its
     * oldest container, which silently loses a box the page still lists. So every box of [old] counts as live, plus
     * each box of [new] that needs a new container: a text id that is not a text box in [old] (a moved text box keeps
     * its container), an image whose rect is not the rect of an image box in [old] (the driver reuses a container by
     * rect; a moved image gets a new one). Ids that change type count on both sides (conservative). Callers drop
     * boxes first, then add. A box dropped by an earlier relayout counts as free in both pools: a dropped text
     * container leaves the driver's list at once; a dropped image container is only blanked until the driver's next
     * page create, but a full image pool now evicts a blanked container before any live one (our one-line change in
     * the vendored driver, `UPSTREAM.md` T1.89; proven on the real driver over a fake GATT, firmware acceptance of the
     * reuse unverified on hardware).
     */
    fun poolOverflow(
        old: PageLayout,
        new: PageLayout,
    ): Boolean {
        val oldTexts = old.texts.map { it.id }.toSet()
        val oldImageRects = old.images.map { it.rect }.toSet()
        val newTexts = new.texts.count { it.id !in oldTexts }
        val newImages = new.images.count { it.rect !in oldImageRects }
        return old.texts.size + newTexts > MAX_TEXT_BOXES || old.images.size + newImages > MAX_IMAGE_BOXES
    }

    private fun PageLayout.ids(): List<String> = texts.map { it.id } + images.map { it.id }

    private fun PageRect.onCanvas(): Boolean = fits(x, width, CANVAS_WIDTH) && fits(y, height, CANVAS_HEIGHT)

    private fun fits(
        start: Int,
        size: Int,
        limit: Int,
    ): Boolean = size > 0 && start in 0..limit - size

    private fun TextBox.outerRect(): PageRect {
        val b = borderWidth
        return PageRect(rect.x - b, rect.y - b, rect.width + 2 * b, rect.height + 2 * b)
    }

    private fun PageRect.overlaps(other: PageRect): Boolean =
        spans(x, width, other.x, other.width) && spans(y, height, other.y, other.height)

    /** Two intervals share a positive length; in Long so no sum overflows. */
    private fun spans(
        a: Int,
        aLength: Int,
        b: Int,
        bLength: Int,
    ): Boolean = a.toLong() < b.toLong() + bLength && b.toLong() < a.toLong() + aLength

    private fun <T> List<T>.anyPair(test: (T, T) -> Boolean): Boolean =
        indices.any { i -> (i + 1 until size).any { j -> test(this[i], this[j]) } }
}
