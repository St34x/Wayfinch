// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.hudcompanion.R
import app.hudcompanion.shell.kit.AppBarAction
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.uitokens.generated.Type
import kotlin.concurrent.thread

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

// The preview's text types (attachments UX section 5): mono for text, body for Markdown, caption for the cut line.
private const val MONO_SP: Int = Type.Phone.MONO_SP // ui-literal-ok: the text preview's mono size (UX section 5)
private const val MONO_LINE_SP: Int = Type.Phone.LABEL_LINE_SP // ui-literal-ok: the mono line of the token set
private const val BODY_SP: Int = Type.Phone.BODY_SP // ui-literal-ok: the Markdown preview's body type (UX section 5)
private const val BODY_LINE_SP: Int = Type.Phone.BODY_LINE_SP // ui-literal-ok: the body line (UX section 5)
private const val CAPTION_SP: Int = Type.Phone.CAPTION_SP // ui-literal-ok: the cut line's caption type (UX 14a)
private const val CAPTION_LINE_SP: Int = Type.Phone.CAPTION_LINE_SP // ui-literal-ok: the caption line (UX 14a)

/**
 * The in-app full-screen preview of a file (attachments UX step 14a): a layer of the activity's
 * content, so it also covers the bottom bar, built from the kit's [PageFrame]: the app bar with the back arrow, the
 * file name as the title (one line, middle cut) and the three dots at the end, over the content on `background`; no
 * composer, nothing else drawn. The bytes are read and decoded off the main thread first ([preparePreview]); only a
 * file that decoded opens the layer, anything else calls `undecodable` and the tap shows the menu. Images and PDF
 * pages are bitmaps, text is literal monospace text, Markdown goes through the chat's one [ChatMarkdown]; there is no
 * web view, no script and no network code here. Back (arrow or gesture) removes the layer and the chat below is as
 * it was. One preview at most. [layer] gives the view the preview is added to (null: there is none, nothing opens).
 */
internal class AssistantPreview(
    private val context: Context,
    private val style: KitStyle,
    private val layer: () -> ViewGroup?,
) {
    private var page: PageFrame? = null
    private var pdf: AssistantPdfColumn? = null
    private var opening = false
    private val main = Handler(Looper.getMainLooper())
    private val back = OnBackInvokedCallback { close() }

    /** The frame on screen, or null: for the instrumented tests of the look. */
    val shown: PageFrame? get() = page

    /** True while a preview is on screen or being prepared. */
    val isOpen: Boolean get() = page != null || opening

    /**
     * Opens the preview of [request]: [onDots] gets the three dots when he taps them (the same menu as the card's),
     * [undecodable] runs on the main thread when there is no preview of this file (other kind, broken file).
     */
    fun open(
        request: PreviewRequest,
        onDots: (View) -> Unit,
        undecodable: () -> Unit,
    ) {
        val host = layer()
        if (isOpen) return
        if (host == null) return undecodable()
        opening = true
        val metrics = context.resources.displayMetrics
        val screen = Size(metrics.widthPixels, metrics.heightPixels)
        thread(name = "file-preview") {
            val prepared = runCatching { preparePreview(request, screen) }.getOrNull()
            main.post {
                opening = false
                if (prepared == null) undecodable() else show(host, request.name, prepared, onDots)
            }
        }
    }

    private fun show(
        host: ViewGroup,
        name: String,
        prepared: Prepared,
        onDots: (View) -> Unit,
    ) {
        val more = AppBarAction(KitGlyph.MORE, context.getString(R.string.app_assistant_file_more)) { dots(onDots) }
        val frame = PageFrame(context, style, name, onBack = ::close, action = more)
        frame.appBar.titleView.ellipsize = TextUtils.TruncateAt.MIDDLE
        fill(frame, prepared)
        host.addView(frame, FrameLayout.LayoutParams(MATCH, MATCH))
        frame.requestApplyInsets() // a layer added after the last insets pass: the bar insets reach it now
        page = frame
        (context as? Activity)
            ?.onBackInvokedDispatcher
            ?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, back)
    }

    private fun dots(onDots: (View) -> Unit) {
        page?.appBar?.actionButton?.let(onDots)
    }

    private fun fill(
        frame: PageFrame,
        prepared: Prepared,
    ) {
        when (prepared.kind) {
            PreviewKind.IMAGE -> frame.addBand(image(checkNotNull(prepared.bitmap)))
            PreviewKind.PDF -> pdfColumn(frame, checkNotNull(prepared.pdf))
            else -> text(frame, prepared)
        }
    }

    private fun image(bitmap: Bitmap): View {
        val picture = ImageView(context) // ui-literal-ok: the platform view draws the decoded bitmap, the kit has none
        picture.setImageBitmap(bitmap)
        picture.adjustViewBounds = true
        picture.scaleType = ImageView.ScaleType.FIT_CENTER
        picture.layoutParams = ViewGroup.LayoutParams(MATCH, WRAP)
        return picture
    }

    private fun pdfColumn(
        frame: PageFrame,
        pages: AssistantPdfPages,
    ) {
        val column = AssistantPdfColumn(context, style, frame.scroll, pages)
        pdf = column
        frame.addBand(column.view)
    }

    /** Text in `mono` on `background` (16 dp side margin, lines wrap) or Markdown; a cut file ends with its line. */
    private fun text(
        frame: PageFrame,
        prepared: Prepared,
    ) {
        val head = checkNotNull(prepared.text)
        val markdown = prepared.kind == PreviewKind.MARKDOWN
        val words =
            if (markdown) {
                style.text(BODY_SP, BODY_LINE_SP, style.onSurface)
            } else {
                style.text(MONO_SP, MONO_LINE_SP, style.onSurface)
            }
        if (markdown) {
            ChatMarkdown(context, style).show(words, head.text)
        } else {
            words.typeface = Typeface.MONOSPACE
            words.text = head.text
        }
        frame.addBlock(words)
        if (!head.truncated) return
        val note = style.text(CAPTION_SP, CAPTION_LINE_SP, style.muted)
        note.setText(R.string.app_assistant_preview_truncated)
        frame.addBlock(note)
    }

    /** Removes the layer (back, the arrow, a revocation): the renderer and pages are closed, the chat is as it was. */
    fun close() {
        val frame = page ?: return
        page = null
        pdf?.close()
        pdf = null
        (context as? Activity)?.onBackInvokedDispatcher?.unregisterOnBackInvokedCallback(back)
        (frame.parent as? ViewGroup)?.removeView(frame)
    }
}
