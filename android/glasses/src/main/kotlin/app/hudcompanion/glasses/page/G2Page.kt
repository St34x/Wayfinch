// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SceneFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The glasses page: [declare] builds it once, [relayout] is the only way to change its structure (one page rebuild in
 * the driver). Both run every check of [LayoutCheck] first and send nothing when one fails, nor while the driver's
 * mic intent is on (a rebuild re-arms the mic from that intent). Each successful call hands the driver exactly one
 * scene frame, so all containers come up in one rebuild instead of one per container.
 *
 * After [declare] every text box holds U+200B (an empty but non-blank text, so the driver creates the page now) and
 * every image box the black [BLANK_TILE_BASE64]. [setText] and [setImage] rewrite ONE declared box in place: the frame
 * carries the box's declared geometry, so the driver updates its container and never shuts the page down or creates
 * it, with the mic on or off. Both refuse an id that is not a box of that type in the current declaration, and
 * [setImage] a bitmap of another size than the box, before any driver call. The page remembers what it wrote: a
 * [relayout] paints an added or moved box with its last content (blank when it has none), and a relayout that only
 * drops boxes re-sends the kept content, because the driver's page stays down until a content write.
 *
 * Capture start (the mic) must wait for [rebuildPending] to be false. The driver reports no completion of a rebuild
 * (its frame call is fire-and-forget), so the page sets the flag with every sent [declare] or [relayout] and only the
 * owner that sees the page up clears it with [pageSettled]; until then the flag stays set (fails closed). One page
 * serves one driver session: after a driver replacement or a long disconnect the owner calls [reset] (or builds a new
 * page) and declares again.
 */
internal class G2Page(
    private val driver: PageDriver,
) {
    private var current: PageLayout? = null
    private var epoch = 0
    private val content = PageContent()
    private val shown = MutableStateFlow<GlassesPicture?>(null)

    /** The layout on the page, or null before the first [declare] (and after [reset]). */
    val layout: PageLayout? @Synchronized get() = current

    /**
     * What the page shows now (T1.417): set after each call that handed the driver a frame ([declare], [relayout],
     * [setText], [setImage]), null before the first one and after [reset]. A refused or unchanged call leaves it.
     */
    val picture: StateFlow<GlassesPicture?> = shown.asStateFlow()

    /** True from a sent [declare] or [relayout] until [pageSettled]; content updates never set it. */
    var rebuildPending = false
        @Synchronized get
        private set

    @Synchronized
    fun declare(layout: PageLayout): PageOutcome =
        if (current != null) PageOutcome.Refused(Refusal.ALREADY_DECLARED) else send(layout.copied(), null)

    /**
     * Refused with [Refusal.POOL_FULL] when the kept plus the new boxes would overflow a driver pool before the
     * dropped ones are freed ([LayoutCheck.poolOverflow]): drop boxes in one relayout, then add in the next. A box
     * dropped by an earlier relayout counts as free: text containers leave the driver at once, and a full image pool
     * reuses a dropped (blanked) container before any live one (our vendored-driver change, `UPSTREAM.md` T1.89).
     * Whether the glasses firmware accepts that reuse is unverified on hardware (one-step check in session S43).
     */
    @Synchronized
    fun relayout(layout: PageLayout): PageOutcome {
        val old = current
        val new = layout.copied()
        return when {
            old == null -> PageOutcome.Refused(Refusal.NOT_DECLARED)
            old == new -> PageOutcome.Unchanged
            else -> send(new, old)
        }
    }

    /** Rewrites the declared text box [id] in place; an empty [text] becomes U+200B (G2Text's empty-line rule). */
    @Synchronized
    fun setText(
        id: String,
        text: String,
    ): PageOutcome {
        val declared = current
        val box = declared?.texts?.firstOrNull { it.id == id }
        val value = text.ifEmpty { SceneFrames.EMPTY_TEXT }
        return when {
            declared == null -> {
                PageOutcome.Refused(Refusal.NOT_DECLARED)
            }

            box == null -> {
                PageOutcome.Refused(Refusal.UNKNOWN_ID)
            }

            text.length > LayoutCheck.MAX_TEXT_CHARS -> {
                PageOutcome.Refused(Refusal.TEXT_TOO_LONG)
            }

            value == (content.text(id) ?: SceneFrames.EMPTY_TEXT) -> {
                PageOutcome.Unchanged
            }

            else -> {
                content.putText(id, value)
                push(SceneFrames.text(box, value, ++epoch))
            }
        }
    }

    /** Re-uploads the declared tile [id] in place; [image] must be exactly the size of the box. */
    @Synchronized
    fun setImage(
        id: String,
        image: PageImage,
    ): PageOutcome {
        val declared = current
        val box = declared?.images?.firstOrNull { it.id == id }
        return when {
            declared == null -> PageOutcome.Refused(Refusal.NOT_DECLARED)
            box == null -> PageOutcome.Refused(Refusal.UNKNOWN_ID)
            image.width != box.rect.width || image.height != box.rect.height -> PageOutcome.Refused(Refusal.WRONG_SIZE)
            !image.wellFormed -> PageOutcome.Refused(Refusal.BAD_IMAGE)
            else -> uploadTile(box, image)
        }
    }

    /** The owner saw the page up after the last sent [declare] or [relayout]: capture may start again. */
    @Synchronized
    fun pageSettled() {
        rebuildPending = false
    }

    /** Forgets the layout and every written content: the next [declare] builds a new page on a new driver session. */
    @Synchronized
    fun reset() {
        current = null
        content.clear()
        rebuildPending = false
        shown.value = null
    }

    private fun uploadTile(
        box: ImageBox,
        image: PageImage,
    ): PageOutcome {
        val data = image.toBmpBase64()
        if (data == content.image(box.id)) return PageOutcome.Unchanged
        content.putImage(box, data, image)
        return push(SceneFrames.image(box, data, ++epoch))
    }

    private fun send(
        layout: PageLayout,
        old: PageLayout?,
    ): PageOutcome {
        val refusal = refusal(layout, old)
        if (refusal != null) return PageOutcome.Refused(refusal)
        content.retain(layout)
        val outcome = push(SceneFrames.structural(layout, old, content, ++epoch), layout)
        current = layout
        rebuildPending = true
        return outcome
    }

    /** Hands the driver [frame], then publishes the picture of [shownLayout] with the content now kept. */
    private fun push(
        frame: SceneFrame,
        shownLayout: PageLayout? = current,
    ): PageOutcome {
        driver.applySceneFrame(frame)
        shown.value = shownLayout?.let(content::snapshot)
        return PageOutcome.Sent
    }

    private fun refusal(
        layout: PageLayout,
        old: PageLayout?,
    ): Refusal? =
        Refusal.IMAGE_OVER_TEXT.takeIf { LayoutCheck.imageOverText(layout) }
            ?: LayoutCheck.ruleViolation(layout)
            ?: Refusal.POOL_FULL.takeIf { old != null && LayoutCheck.poolOverflow(old, layout) }
            ?: Refusal.MIC_ON.takeIf { driver.micIntended() }

    private companion object {
        /** A copy of the caller's lists, so what is checked is what is sent and kept (the boxes are immutable). */
        fun PageLayout.copied(): PageLayout = PageLayout(texts.toList(), images.toList())
    }
}
