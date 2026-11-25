// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Stroke

private const val PAGE_GAP_DP: Int = Space.Phone.S_DP // ui-literal-ok: 8 dp between pages (UX section 5)
private const val PAGE_LINE_DP: Int = Stroke.Phone.HAIRLINE_DP // ui-literal-ok: the page's hairline (UX section 5)
private const val AHEAD = 2 // viewport heights below the visible part that already hold a drawn page
private const val BEHIND = 1 // viewport heights above it that keep theirs

/**
 * The pages of a PDF one under the other in [scroll] (attachments UX step 14a): a full-width sheet with a
 * hairline per page, 8 dp apart. Pages are drawn one at a time while the scroll nears them and their bitmaps are given
 * back once they lie more than a screen above or two below the visible part, so a file of any length holds a few
 * screen-sized bitmaps at most. [pump] is the one step: draw the next page that is wanted, or release what is far.
 */
internal class AssistantPdfColumn(
    context: Context,
    private val style: KitStyle,
    private val scroll: ScrollView,
    private val pages: AssistantPdfPages,
) {
    val view: LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
    private val slots = mutableListOf<ImageView>()
    private var busy = false
    private var over = false
    private var filled = 0 // pixels the placed pages take in the column (a page not laid out yet counts too)

    init {
        scroll.viewTreeObserver.addOnScrollChangedListener { pump() }
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> pump() }
        pump()
    }

    /** Releases the pages far from the visible part and starts the drawing of the next wanted one. */
    fun pump() {
        if (over || busy) return
        val low = scroll.scrollY - BEHIND * scroll.height
        val high = scroll.scrollY + AHEAD * scroll.height
        slots.filter { it.bottom < low || it.top > high }.forEach(::release)
        val missing = slots.indexOfFirst { it.drawable == null && it.bottom >= low && it.top <= high }
        val next = slots.size.takeIf { it < pages.count && filled <= high }
        (if (missing >= 0) missing else next)?.let(::draw)
    }

    private fun draw(index: Int) {
        busy = true
        pages.render(index) { sheet ->
            busy = false
            when {
                over || sheet == null -> {
                    sheet?.recycle()
                    over = true
                }

                else -> {
                    place(index, sheet)
                    pump()
                }
            }
        }
    }

    private fun place(
        index: Int,
        sheet: Bitmap,
    ) {
        if (index == slots.size) filled += sheet.height + style.px(PAGE_GAP_DP) + 2 * style.px(PAGE_LINE_DP)
        val image = slots.getOrNull(index) ?: slot().also { slots.add(it) }
        val params = LinearLayout.LayoutParams(sheet.width, sheet.height)
        params.topMargin = style.px(PAGE_GAP_DP)
        image.layoutParams = params
        image.setImageBitmap(sheet)
    }

    private fun slot(): ImageView {
        val image = ImageView(view.context) // ui-literal-ok: the platform view draws a page bitmap, the kit has none
        val line = style.px(PAGE_LINE_DP)
        image.setPadding(line, line, line, line)
        val outline = GradientDrawable() // ui-literal-ok: the page's hairline, as the answer card's
        outline.setStroke(line, style.outlineVariant)
        image.background = outline
        view.addView(image)
        return image
    }

    private fun release(image: ImageView) {
        val sheet = (image.drawable as? BitmapDrawable)?.bitmap
        image.setImageDrawable(null)
        sheet?.recycle()
    }

    /** The preview closed: every page is given back and the renderer is closed. */
    fun close() {
        over = true
        slots.forEach(::release)
        pages.close()
    }
}
