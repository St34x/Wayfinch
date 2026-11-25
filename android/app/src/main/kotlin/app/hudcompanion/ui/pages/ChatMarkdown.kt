// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.text.Selection
import android.text.Spannable
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.method.MovementMethod
import android.text.style.ClickableSpan
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.TextView
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.uitokens.generated.Type
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.MarkwonPlugin
import io.noties.markwon.MarkwonSpansFactory
import io.noties.markwon.core.CoreProps
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.core.spans.LinkSpan
import org.commonmark.node.Link

/**
 * The one place where chat text becomes Markdown spans: the question bubble and the answer card both call [show].
 * Markwon core only (no image, HTML or linkify module); the only plugin is the link rule of [httpsLinkPlugin], so a
 * link is a link only when [HttpsLink.accepts] says so and nothing opens before his tap. The text the caller keeps (the
 * stored entry, the clipboard copy) is never this view's text: [show] reads [source] and writes spans, nothing flows
 * back. The look is the operator's OPEN-6 A / OPEN-7 pick (2026-11-21): words `on_surface`, links `accent` and
 * underlined, code monospace at the `mono` size on `surface_variant` (`surface_well` inside the `surface_variant`
 * question bubble), bare addresses plain text; every value is a token of [KitStyle] or [Type].
 */
internal class ChatMarkdown(
    context: Context,
    style: KitStyle,
    open: (Context, Uri) -> Unit = ::startBrowser,
) {
    private val onCard: Markwon = markwon(context, open, chatLook(style, style.surfaceVariant))
    private val onBubble: Markwon = markwon(context, open, chatLook(style, style.surfaceWell))
    private val tapOnly: MovementMethod = tapOnlyLinks()

    /**
     * Shows [source] as Markdown in [view]. True when the result holds a tappable link; only then the view gets the
     * tap-only movement method, so a text without a link keeps the plain view it had before (no focus, no click).
     * [inBubble] is true for the `surface_variant` question bubble, where code sits on `surface_well` to stay visible.
     */
    fun show(
        view: TextView,
        source: String,
        inBubble: Boolean = false,
    ): Boolean {
        (if (inBubble) onBubble else onCard).setMarkdown(view, source)
        val shown = view.text
        val tappable = shown is Spanned && shown.getSpans(0, shown.length, ClickableSpan::class.java).isNotEmpty()
        view.movementMethod = if (tappable) tapOnly else null
        return tappable
    }
}

/** The one Markwon build: core only, the project's own link plugin carrying the chat look. */
private fun markwon(
    context: Context,
    open: (Context, Uri) -> Unit,
    look: (MarkwonTheme.Builder) -> Unit,
): Markwon = Markwon.builder(context).usePlugin(httpsLinkPlugin(open, look)).build()

/** OPEN-6 A as a Markwon theme: `accent` underlined links, monospace code at the `mono` size on [codeBackground]. */
private fun chatLook(
    style: KitStyle,
    codeBackground: Int,
): (MarkwonTheme.Builder) -> Unit =
    { theme ->
        val codeSize = style.spPx(Type.Phone.MONO_SP) // ui-literal-ok: KitStyle has no mono size, Markwon sizes code
        theme
            .linkColor(style.accent)
            .isLinkUnderlined(true)
            .codeTextColor(style.onSurface)
            .codeBlockTextColor(style.onSurface)
            .codeBackgroundColor(codeBackground)
            .codeBlockBackgroundColor(codeBackground)
            .codeTypeface(Typeface.MONOSPACE)
            .codeBlockTypeface(Typeface.MONOSPACE)
            .codeTextSize(codeSize)
            .codeBlockTextSize(codeSize)
    }

/** What a chat link may be, and what a touch on it counts as. */
internal object HttpsLink {
    private const val SCHEME = "https://"

    /** True only for `https` (any case) with a non-empty host and no white space or control character. */
    fun accepts(destination: String): Boolean {
        val plain = destination.none { it.isWhitespace() || it.isISOControl() }
        return plain && destination.startsWith(SCHEME, ignoreCase = true) && host(destination).isNotEmpty()
    }

    /** The host between the scheme and the first `/`, `?` or `#`, without user info and port. */
    private fun host(destination: String): String =
        destination
            .substring(SCHEME.length)
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('@')
            .substringBefore(':')

    /** True when a touch that lasted [pressMs] is a tap; one of [longPressMs] or more is the long press that copies. */
    fun isTap(
        pressMs: Long,
        longPressMs: Long,
    ): Boolean = pressMs < longPressMs
}

/** The https-only rule for Markwon's core `Link` node: no span (plain words) for any other destination. */
private fun httpsLinkPlugin(
    open: (Context, Uri) -> Unit,
    look: (MarkwonTheme.Builder) -> Unit,
): MarkwonPlugin =
    object : AbstractMarkwonPlugin() {
        override fun configureTheme(builder: MarkwonTheme.Builder) = look(builder)

        override fun configureSpansFactory(builder: MarkwonSpansFactory.Builder) {
            builder.setFactory(Link::class.java) { configuration, props ->
                val destination = CoreProps.LINK_DESTINATION.require(props)
                if (HttpsLink.accepts(destination)) {
                    LinkSpan(configuration.theme(), destination, configuration.linkResolver())
                } else {
                    null
                }
            }
        }

        override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
            builder.linkResolver { view, link -> if (HttpsLink.accepts(link)) open(view.context, Uri.parse(link)) }
        }
    }

/** Links react to a tap only: the release of a long press (which copies the card's text) never follows a link. */
private fun tapOnlyLinks(): MovementMethod {
    return object : LinkMovementMethod() {
        override fun onTouchEvent(
            widget: TextView,
            buffer: Spannable,
            event: MotionEvent,
        ): Boolean {
            val pressMs = event.eventTime - event.downTime
            val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
            val held = event.action == MotionEvent.ACTION_UP && !HttpsLink.isTap(pressMs, longPressMs)
            if (held) Selection.removeSelection(buffer)
            return held || super.onTouchEvent(widget, buffer, event)
        }
    }
}

/** Hands the address to the system: the app Android picks for https; nothing happens when none handles it. */
private fun startBrowser(
    context: Context,
    uri: Uri,
) {
    val view = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
    try {
        context.startActivity(view)
    } catch (_: ActivityNotFoundException) {
        // no browser on the phone: the link stays, nothing opens
    }
}
