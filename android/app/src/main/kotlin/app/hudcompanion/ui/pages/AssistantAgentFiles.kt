// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.conversation.ChatFile
import app.hudcompanion.conversation.grantedShare
import app.hudcompanion.conversation.grantedView
import app.hudcompanion.conversation.receivedUri
import app.hudcompanion.hermeslink.link.files.DownloadFailure
import app.hudcompanion.hermeslink.link.files.DownloadResult
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitShareBar
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.uitokens.generated.Component
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val PERCENT = 100L // whole percents of a download's bytes

// The agent's file row (attachments UX section 5, sheet 4 frames 1-3): the tokens it reads.
private const val ROW_DP: Int = Size.Phone.ROW_H_DP // ui-literal-ok: the file row's 56 dp (UX section 5)
private const val BOX_DP: Int = Size.Phone.TOUCH_MIN_DP // ui-literal-ok: the three dots' 48 dp box (UX 5)
private const val GLYPH_DP: Int = Size.Phone.ICON_DP // ui-literal-ok: the file glyph and the dots, 24 dp (UX 5)
private const val GAP_DP: Int = Space.Phone.S_DP // ui-literal-ok: glyph to name, as his card (UX section 5)
private const val DOTS_EDGE_DP: Int = Space.Phone.S_DP // ui-literal-ok: the dots box 8 dp from the card edge (UX 5)
private const val CARD_PAD_DP: Int = Component.Card.PADDING_DP // ui-literal-ok: the answer card's side padding
private const val NAME_SP: Int = Type.Phone.LABEL_SP // ui-literal-ok: the name's label type (UX section 5)
private const val NAME_LINE_SP: Int = Type.Phone.LABEL_LINE_SP // ui-literal-ok: the name's label line (UX 5)
private const val NAME_WEIGHT: Int = Type.Phone.WEIGHT_MEDIUM // ui-literal-ok: the name's medium weight (UX 5)

/** The caption lines that read in `critical`: a failed download and a failed save. */
private val CRITICAL_LINES = setOf(AgentFileLine.FAILED, AgentFileLine.SAVE_FAILED)

/**
 * The agent's file cards of the chat (attachments UX steps 12-18, sheet 2 M5-M11): each [card] is drawn by [row] in
 * the answer card; a tap opens the in-app full-screen preview of the file (downloaded into the received cache first,
 * the 4 dp bar, the dots dead meanwhile) and, for a file with no preview or one that cannot be decoded, the three-dots
 * menu; the menu's Save, Share and Open in another app
 * download first when the file is not on the phone. Save asks the owner for the system 'save as' ([onSave]) and gets
 * the place back in [saved]. His own sent files get the same dots, menu and preview while the screen knows the file he
 * picked ([hisDots], [hisTap]). What runs lives for this screen only; [redraw] draws the chat again.
 */
@Suppress("TooManyFunctions", "LongParameterList") // reason: one small step each; the screen's layer is the 5th input
internal class AgentFiles(
    private val context: Context,
    private val style: KitStyle,
    private val views: AssistantViews,
    private val host: AssistantHost,
    layer: () -> ViewGroup? = { null },
) {
    var redraw: () -> Unit = {}
    val menu = AgentFileMenu(context, style)

    /** The in-app full-screen preview a tap on a file card opens ([AssistantPreview]); [layer] is its parent view. */
    val preview = AssistantPreview(context, style, layer)
    private val flow = SaveFlow(context)
    private val runs = mutableMapOf<String, AgentFileRun>()
    private val notes = mutableMapOf<Pair<String, Long?>, HisNote>()
    private val dots = mutableMapOf<String, View>()
    private val hisAnchors = mutableMapOf<Pair<String, Long?>, View>()
    private val main = Handler(Looper.getMainLooper())

    /** Starts the system 'save as' for the owner (`startActivityForResult`); its answer comes back to [saved]. */
    var onSave: (Intent) -> Unit
        get() = flow.onSave
        set(value) {
            flow.onSave = value
        }

    /** The card of the agent's [file] (null: his own file) with what runs on it and whether it is on the phone. */
    fun card(file: ChatFile): AgentFileCard? =
        file.fileId?.let { id -> agentFileCard(file, runs[id], host.keptFile(id) != null) }

    /**
     * One 56 dp row: the file glyph, the name (`label`, one line, middle cut) over its one caption line, the three
     * dots (`more`, 24 dp in a 48 dp box, 8 dp from the card's right edge, 38 % and dead when [offline] leaves nothing
     * to do), and the 4 dp bar along the bottom while it downloads.
     */
    fun row(
        card: AgentFileCard,
        offline: Boolean,
    ): View {
        val dead = card.dead(offline)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        row.minimumHeight = style.px(ROW_DP)
        val glyph = View(context).apply { background = KitGlyph.FILE.drawable(style) }
        val box = style.px(GLYPH_DP)
        row.addView(glyph, LinearLayout.LayoutParams(box, box).apply { marginEnd = style.px(GAP_DP) })
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val caption = captionView(card)
        words.addView(nameView(card.card.name), LinearLayout.LayoutParams(WRAP, WRAP))
        words.addView(caption, LinearLayout.LayoutParams(WRAP, WRAP))
        row.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        val more = dotsView(card, dead)
        val edge = style.px(DOTS_EDGE_DP) - style.px(CARD_PAD_DP)
        row.addView(more, LinearLayout.LayoutParams(style.px(BOX_DP), style.px(BOX_DP)).apply { marginEnd = edge })
        column.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
        addBar(column, card, caption.text)
        column.contentDescription = context.getString(R.string.app_assistant_file_card, card.card.name, caption.text)
        column.isEnabled = !dead
        column.setOnClickListener { if (!dead) tap(card) }
        listOf(glyph, words).forEach { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        dots[card.fileId] = more
        return column
    }

    private fun nameView(name: String): TextView =
        style.text(NAME_SP, NAME_LINE_SP, style.onSurface).apply {
            text = name
            typeface = Typeface.create(Typeface.DEFAULT, NAME_WEIGHT, false)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }

    /** The one caption line under the name: `critical` for a failed download or save, `muted` otherwise. */
    private fun captionView(card: AgentFileCard): TextView =
        views.caption(if (card.line in CRITICAL_LINES) style.critical else style.muted).apply {
            text = captionOf(card)
        }

    /** The 4 dp bar along the bottom of [column] while [card] downloads (none otherwise). */
    private fun addBar(
        column: LinearLayout,
        card: AgentFileCard,
        description: CharSequence,
    ) {
        val share = card.card.share ?: return
        val bar = KitShareBar(context, style, description, style.surfaceVariant)
        bar.show(share)
        column.addView(bar)
    }

    private fun dotsView(
        card: AgentFileCard,
        dead: Boolean,
    ): View = fileDots(context, style, dead) { more(card) }

    /** A tap: the file opens its preview (downloaded first when it is not on the phone); no preview: the menu. */
    private fun tap(card: AgentFileCard) {
        withFile(card) { file ->
            preview.open(keptRequest(card.card.name, file), { menuAt(card, it) }, { more(card) })
        }
    }

    private fun more(card: AgentFileCard) {
        val anchor = dots[card.fileId] ?: return
        // after a redraw the dots are new and not laid out yet: the menu opens once they are
        anchor.post { menuAt(card, anchor) }
    }

    private fun menuAt(
        card: AgentFileCard,
        anchor: View,
    ) {
        menu.show(
            anchor,
            { save(card) },
            { withFile(card) { share(card, it) } },
            { withFile(card) { open(card, it) } },
        )
    }

    /** Save (UX step 13a): the file on the phone first (the bar runs while it downloads), then the system 'save as'. */
    fun save(card: AgentFileCard) {
        if (runs[card.fileId]?.state == AgentFileState.SAVE_FAILED) {
            runs.remove(card.fileId)
            redraw()
        }
        val failed = {
            runs[card.fileId] = AgentFileRun(AgentFileState.SAVE_FAILED)
            redraw()
        }
        withFile(card) { file -> flow.ask(SaveJob(card.card.name, card.mime, { file.inputStream() }, failed)) }
    }

    /** The system 'save as' came back with [uri] (null: he cancelled, nothing is written anywhere). */
    fun saved(uri: Uri?) = flow.saved(uri)

    /** His own [card] with the file he picked (null: unknown now) and what the last Save or Open left on it. */
    fun his(
        card: AssistantFileCard,
        source: String?,
    ): AssistantFileCard = card.copy(source = source, note = notes[card.name to card.size])

    /** The three dots of his own [card], or null while the phone does not know the file he picked (UX step 18b). */
    fun hisDots(card: AssistantFileCard): View? {
        val source = card.source ?: return null
        val uri = Uri.parse(source)
        return fileDots(context, style, dead = false) { anchor -> hisMenu(card, uri, anchor) }.also {
            hisAnchors[card.name to card.size] = it
        }
    }

    private fun hisMenu(
        card: AssistantFileCard,
        uri: Uri,
        anchor: View,
    ) = menu.show(anchor, { saveHis(card) }, { hisShare(uri) }, { hisOpen(card, uri) })

    /** A tap on his own [card]: its preview, read only (null: the file is not known, no tap); else the menu. */
    fun hisTap(card: AssistantFileCard): (() -> Unit)? {
        val uri = card.source?.let(Uri::parse) ?: return null
        val request = pickedRequest(context, card.name, uri)
        return {
            val atDots = { hisAnchors[card.name to card.size]?.let { hisMenu(card, uri, it) } }
            preview.open(request, { hisMenu(card, uri, it) }, { atDots() })
        }
    }

    /** Save of his own file: the bytes he picked go to the place he chooses. */
    fun saveHis(card: AssistantFileCard) {
        val source = card.source ?: return
        val uri = Uri.parse(source)
        val key = card.name to card.size
        notes.remove(key)
        val read = { context.contentResolver.openInputStream(uri) ?: throw IOException("no stream") }
        flow.ask(
            SaveJob(card.name, mimeOf(uri), read) {
                notes[key] = HisNote.SAVE_FAILED
                redraw()
            },
        )
    }

    /** The type the provider of the picked [uri] reports (read when he taps, never while drawing); null: unknown. */
    private fun mimeOf(uri: Uri): String? = runCatching { context.contentResolver.getType(uri) }.getOrNull()

    private fun hisShare(uri: Uri) = context.startActivity(grantedShare(uri, mimeOf(uri)))

    private fun hisOpen(
        card: AssistantFileCard,
        uri: Uri,
    ) {
        val key = card.name to card.size
        try {
            context.startActivity(grantedView(uri, mimeOf(uri)))
            if (notes[key] == HisNote.NO_APP) notes.remove(key)
        } catch (expected: ActivityNotFoundException) {
            notes[key] = HisNote.NO_APP // no app takes it: his card says so, as the agent's does
        }
        redraw()
    }

    private fun withFile(
        card: AgentFileCard,
        then: (File) -> Unit,
    ) {
        host.keptFile(card.fileId)?.let(then) ?: fetch(card) { then(it) }
    }

    /** Downloads [card]'s file off the main thread; the bar follows each whole percent; [then] gets the stored file. */
    private fun fetch(
        card: AgentFileCard,
        then: (File) -> Unit,
    ) {
        val id = card.fileId
        runs[id] = AgentFileRun(AgentFileState.DOWNLOADING, 0L)
        redraw()
        val total = card.card.size?.takeIf { it > 0 }
        thread(name = "file-download") {
            var shown = -1L
            val result =
                host.fetchFile(id) { done ->
                    val step = total?.let { done * PERCENT / it } ?: 0L
                    if (step != shown) {
                        shown = step
                        main.post {
                            runs[id] = AgentFileRun(AgentFileState.DOWNLOADING, done)
                            redraw()
                        }
                    }
                }
            main.post { finished(id, result, then) }
        }
    }

    private fun finished(
        id: String,
        result: DownloadResult,
        then: (File) -> Unit,
    ) {
        when (result) {
            is DownloadResult.Saved -> runs.remove(id)
            is DownloadResult.Failed -> if (result.failure == DownloadFailure.EXPIRED) runs.remove(id) else failed(id)
        }
        redraw()
        if (result is DownloadResult.Saved) then(result.file)
    }

    private fun failed(id: String) {
        runs[id] = AgentFileRun(AgentFileState.FAILED)
    }

    private fun share(
        card: AgentFileCard,
        file: File,
    ) {
        context.startActivity(grantedShare(receivedUri(context, file, card.card.name), card.mime))
    }

    /** Open in another app; no app that takes it: the caption says so, Share stays. */
    private fun open(
        card: AgentFileCard,
        file: File,
    ) {
        try {
            context.startActivity(grantedView(receivedUri(context, file, card.card.name), card.mime))
            if (runs[card.fileId]?.state == AgentFileState.NO_APP) runs.remove(card.fileId)
        } catch (expected: ActivityNotFoundException) {
            runs[card.fileId] = AgentFileRun(AgentFileState.NO_APP) // no app takes it: the caption says so
        }
        redraw()
    }

    private fun captionOf(card: AgentFileCard): String {
        val size = card.card.size?.let { Formatter.formatShortFileSize(context, it) }
        return when (card.line) {
            AgentFileLine.PROGRESS -> progress(card.card.done ?: 0L, size)
            AgentFileLine.EXPIRED -> context.getString(R.string.app_assistant_file_expired)
            AgentFileLine.FAILED -> context.getString(R.string.app_assistant_file_download_failed)
            AgentFileLine.NO_APP -> context.getString(R.string.app_assistant_file_no_app)
            AgentFileLine.SAVE_FAILED -> context.getString(R.string.app_assistant_file_save_failed)
            AgentFileLine.META -> meta(size, card.card.type ?: kindWord(card.kind))
        }
    }

    private fun progress(
        done: Long,
        size: String?,
    ): String {
        val stored = Formatter.formatShortFileSize(context, done)
        return size?.let { context.getString(R.string.app_assistant_file_progress, stored, it) } ?: stored
    }

    private fun meta(
        size: String?,
        type: String?,
    ): String =
        if (size != null && type != null) {
            context.getString(R.string.app_assistant_file_meta, size, type)
        } else {
            size ?: type.orEmpty()
        }

    /** The server's kind word when the name has no ending (UX section 5): Image, Video, Audio, Document. */
    private fun kindWord(kind: String?): String? =
        when (kind) {
            "image" -> context.getString(R.string.app_assistant_kind_image)
            "video" -> context.getString(R.string.app_assistant_kind_video)
            "audio" -> context.getString(R.string.app_assistant_kind_audio)
            "document" -> context.getString(R.string.app_assistant_kind_document)
            else -> null
        }
}

/**
 * His own sent files this run of the screen, by name and size: the uri he picked, so that his card can offer Save,
 * Share and Open while the phone can still read the file (UX step 18b). Nothing is stored; a restart forgets them.
 */
internal class FilePicks {
    private val uris = mutableMapOf<Pair<String, Long?>, String>()

    /** [files] left with a message: their picked uris are known from now on (the newest pick of a name wins). */
    fun remember(files: List<PendingFile>) {
        files.forEach { uris[it.name to it.size] = it.uri }
    }

    /** The picked uri of the file [name] of [size] bytes, or null: the phone no longer holds it. */
    fun sourceOf(
        name: String,
        size: Long?,
    ): String? = uris[name to size]
}
