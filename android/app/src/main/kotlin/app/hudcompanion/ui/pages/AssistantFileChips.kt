// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.hermeslink.link.files.UploadSource
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitShareBar
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.uitokens.generated.Radius
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type
import java.io.IOException
import java.util.Locale

private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val CHIP_SHARE_PERCENT = 57 // the agent chip's strip share (KitAgentChip), reused for one file chip
private const val PERCENT = 100

// The pending file chip's look (attachments UX section 5): the tokens it reads. No KitStyle reader exists for a chip,
// so each read carries the gate's line marker.
private const val CHIP_HEIGHT_DP: Int = Size.Phone.CHIP_H_DP // ui-literal-ok: the chip height token (UX section 5)
private const val CHIP_RADIUS_DP: Int = Radius.NESTED_DP // ui-literal-ok: the nested radius token (UX section 5)
private const val CHIP_START_DP: Int = Space.Phone.SM_DP // ui-literal-ok: the chip text's start padding (UX 5)
private const val CHIP_GAP_DP: Int = Space.Phone.S_DP // ui-literal-ok: the chips' gap and end padding (UX 5)
private const val CHIP_CLOSE_DP: Int = Size.Phone.ICON_S_DP // ui-literal-ok: the x's 16 dp box (UX section 5)
private const val CHIP_NAME_SP: Int = Type.Phone.LABEL_SP // ui-literal-ok: the name's label type (UX section 5)
private const val CHIP_NAME_LINE_SP: Int = Type.Phone.LABEL_LINE_SP // ui-literal-ok: the name's label line (UX 5)
private const val CHIP_NAME_WEIGHT: Int = Type.Phone.WEIGHT_MEDIUM // ui-literal-ok: the name's medium weight (UX 5)

/** The system document picker for one file of any type, openable only (OPEN-1 (a)); asks for no permission. */
internal fun attachIntent(): Intent =
    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
    }

/**
 * What the provider says of the picked [uri]: its display name and size (`OpenableColumns`) and its type; null when
 * it cannot be read or has no name left after [shownFileName]. Reads one row of metadata, never the bytes.
 */
internal fun readPick(
    resolver: ContentResolver,
    uri: Uri,
): PendingFile? =
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (!it.moveToFirst()) return@use null
            val nameAt = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeAt = it.getColumnIndex(OpenableColumns.SIZE)
            val name = shownFileName(if (nameAt >= 0) it.getString(nameAt) else null) ?: return@use null
            val size = if (sizeAt >= 0 && !it.isNull(sizeAt)) it.getLong(sizeAt) else null
            PendingFile(uri.toString(), name, size, resolver.getType(uri))
        }
    }.getOrNull()

/** The server's cap in 1024 steps (`500 MB` for 524288000 bytes), worded from the size strings. */
internal fun capText(
    context: Context,
    bytes: Long,
): String {
    val (number, unit) = binarySize(bytes, Locale.getDefault())
    val res =
        when (unit) {
            SizeUnit.BYTES -> R.string.app_assistant_size_bytes
            SizeUnit.KB -> R.string.app_assistant_size_kb
            SizeUnit.MB -> R.string.app_assistant_size_mb
            SizeUnit.GB -> R.string.app_assistant_size_gb
        }
    return context.getString(res, number)
}

/**
 * The composer's attach glyph and its row of pending file chips (attachments sheet 1, frames 1 and 4): the paperclip
 * in a 48 dp box for the field's leading slot, and a 48 dp row for its top slot that scrolls sideways and never
 * wraps; each chip is `name · size` (the name cut in the middle, so its ending stays) with an x whose touch target is
 * 48 x 48 dp. [onAttach] gets a tap on the enabled glyph, [onRemove] the uri of the chip whose x was tapped.
 */
internal class AssistantAttach(
    private val context: Context,
    private val style: KitStyle,
    private val views: AssistantViews,
) {
    val button: FrameLayout = FrameLayout(context).apply { id = View.generateViewId() }
    private val chips = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    val row: HorizontalScrollView =
        HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            minimumHeight = style.px(Size.Phone.TOUCH_MIN_DP)
            addView(chips, FrameLayout.LayoutParams(WRAP, style.px(Size.Phone.TOUCH_MIN_DP)))
            visibility = View.GONE
        }
    var onAttach: () -> Unit = {}
    var onRemove: (String) -> Unit = {}

    init {
        val glyph = style.px(AssistantGeometry.SEND_GLYPH_DP)
        button.contentDescription = context.getString(R.string.app_assistant_attach)
        button.background = style.ripple()
        button.foreground = style.focusRing(style.px(AssistantGeometry.BUBBLE_RADIUS_DP).toFloat())
        button.isFocusable = true
        val clip = View(context).apply { background = KitGlyph.ATTACH.drawable(style, style.composerIcon) }
        clip.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        button.addView(clip, FrameLayout.LayoutParams(glyph, glyph, Gravity.CENTER))
        button.setOnClickListener { if (button.isEnabled) onAttach() }
        chips.setPadding(style.px(CHIP_GAP_DP), 0, 0, 0)
    }

    /** The glyph on ([ready]) or at 38 % and dead; the chips of [files] (none: the row is gone). */
    fun draw(
        files: List<PendingFile>,
        ready: Boolean,
    ) {
        button.isEnabled = ready
        button.alpha = (if (ready) PERCENT else AssistantGeometry.SEND_DISABLED_PERCENT) / PERCENT.toFloat()
        chips.removeAllViews()
        // each cell carries the gap after its pill as end padding, so the x's 48 dp target fits inside the cell
        files.forEach { file -> chips.addView(chip(file), LinearLayout.LayoutParams(WRAP, MATCH)) }
        row.visibility = if (files.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Says `Added <name>` to TalkBack after a pick. */
    fun announceAdded(file: PendingFile) {
        row.announceForAccessibility(context.getString(R.string.app_assistant_attach_added, file.name))
    }

    /** One chip in a 48 dp high cell: the 32 dp pill centred, its x reachable over 48 x 48 dp. */
    private fun chip(file: PendingFile): View {
        val pill = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val fill = GradientDrawable() // ui-literal-ok: the chip's pill fill, as his bubble's (AssistantViews)
        fill.setColor(style.surfaceVariant)
        fill.cornerRadius = style.px(CHIP_RADIUS_DP).toFloat()
        pill.background = fill
        pill.setPadding(style.px(CHIP_START_DP), 0, style.px(CHIP_GAP_DP), 0)
        val size = file.size?.let { Formatter.formatShortFileSize(context, it) }
        val name = nameView(file.name)
        pill.addView(name, LinearLayout.LayoutParams(WRAP, WRAP))
        size?.let {
            val meta = views.caption(style.muted)
            meta.text = context.getString(R.string.app_assistant_file_meta, "", it)
            meta.isSingleLine = true
            meta.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            pill.addView(meta, LinearLayout.LayoutParams(WRAP, WRAP))
        }
        pill.contentDescription =
            size?.let { context.getString(R.string.app_assistant_attach_chip, file.name, it) } ?: file.name
        pill.isScreenReaderFocusable = true
        val close = closeView(file)
        val box = style.px(CHIP_CLOSE_DP)
        pill.addView(close, LinearLayout.LayoutParams(box, box).apply { marginStart = style.px(CHIP_GAP_DP) })
        val cell = FrameLayout(context)
        cell.setPadding(0, 0, style.px(CHIP_GAP_DP), 0)
        cell.addView(pill, FrameLayout.LayoutParams(WRAP, style.px(CHIP_HEIGHT_DP), Gravity.CENTER_VERTICAL))
        name.maxWidth = nameRoom(size)
        cell.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ -> view.touchDelegate = closeTarget(view, close) }
        return cell
    }

    private fun nameView(name: String): TextView =
        style.text(CHIP_NAME_SP, CHIP_NAME_LINE_SP, style.onSurface).apply {
            text = name
            typeface = Typeface.create(Typeface.DEFAULT, CHIP_NAME_WEIGHT, false)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    /** The width the name may take: the chip's 57 % of the screen less its paddings, the size text and the x. */
    private fun nameRoom(size: String?): Int {
        val chip = context.resources.displayMetrics.widthPixels * CHIP_SHARE_PERCENT / PERCENT
        val probe = views.caption(style.muted)
        val meta = size?.let { probe.paint.measureText(context.getString(R.string.app_assistant_file_meta, "", it)) }
        val fixed = style.px(CHIP_START_DP + CHIP_GAP_DP + CHIP_CLOSE_DP + CHIP_GAP_DP)
        return (chip - fixed - (meta?.toInt() ?: 0)).coerceAtLeast(0)
    }

    private fun closeView(file: PendingFile): View =
        View(context).apply {
            background = KitGlyph.CLOSE.drawable(style)
            contentDescription = context.getString(R.string.app_assistant_attach_remove, file.name)
            isClickable = true
            isFocusable = true
            setOnClickListener { onRemove(file.uri) }
        }

    /** The x's hit area: 48 x 48 dp around its centre, inside the cell. */
    private fun closeTarget(
        cell: View,
        close: View,
    ): TouchDelegate {
        val hit = Rect()
        close.getHitRect(hit)
        (close.parent as View).let { hit.offset(it.left, it.top) }
        val half = style.px(Size.Phone.TOUCH_MIN_DP) / 2
        val cx = hit.centerX()
        val cy = hit.centerY()
        hit.set(cx - half, cy - half, cx + half, cy + half)
        hit.intersect(0, 0, cell.width, cell.height)
        return TouchDelegate(hit, close)
    }
}

/** The picked [file] as the link's upload source: its bytes through the picker's grant, read afresh per attempt. */
internal fun uploadSource(
    resolver: ContentResolver,
    file: PendingFile,
): UploadSource =
    UploadSource(file.name, file.mime, file.size) {
        resolver.openInputStream(Uri.parse(file.uri)) ?: throw IOException("no stream")
    }

private const val CARD_PAD_DP: Int = Space.Phone.SM_DP // ui-literal-ok: his card's 12 dp padding (UX section 5)
private const val CARD_RADIUS_DP: Int = Radius.CONTAINER_DP // ui-literal-ok: his card's radius 12, as his bubble
private const val CARD_GLYPH_DP: Int = Size.Phone.ICON_DP // ui-literal-ok: the file glyph's 24 dp (UX section 5)
private const val CARD_GAP_DP: Int = Space.Phone.S_DP // ui-literal-ok: 8 dp between his cards (UX section 5)
private const val CARD_DOTS_DP: Int = Size.Phone.TOUCH_MIN_DP // ui-literal-ok: the three dots' 48 dp box (UX 5)

/**
 * His file card (attachments UX section 5, sheet 2 M1-M4): end-aligned, 80 % of the content width as drawn on sheet 2
 * (every card that wide, the UX's "at most"), `surface_variant`, radius 12, padding 12; the file glyph, the name
 * (`label`, one line, middle cut) and the caption (`caption`, `muted`): `<size> · <type>`, or `<done> of <total>`
 * while its upload runs, with the 4 dp determinate bar on `background` under the name and caption (not under the
 * glyph, as drawn). TalkBack reads `File <name>, <caption>`.
 */
@Suppress("LongParameterList", "CyclomaticComplexMethod") // reason: his card and its optional dots, one drawing
internal fun hisFileCard(
    context: Context,
    style: KitStyle,
    views: AssistantViews,
    card: AssistantFileCard,
    dots: View? = null,
    onTap: (() -> Unit)? = null,
): View {
    val pad = style.px(CARD_PAD_DP)
    val column = LinearLayout(context)
    column.orientation = LinearLayout.VERTICAL
    column.setPadding(pad, pad, pad, pad)
    val fill = GradientDrawable() // ui-literal-ok: his card's fill, as his bubble's (AssistantViews)
    fill.setColor(style.surfaceVariant)
    fill.cornerRadius = style.px(CARD_RADIUS_DP).toFloat()
    column.background = fill
    val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    val glyph = View(context).apply { background = KitGlyph.FILE.drawable(style) }
    val box = style.px(CARD_GLYPH_DP)
    row.addView(glyph, LinearLayout.LayoutParams(box, box).apply { marginEnd = style.px(CARD_GAP_DP) })
    val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val name =
        style.text(CHIP_NAME_SP, CHIP_NAME_LINE_SP, style.onSurface).apply {
            text = card.name
            typeface = Typeface.create(Typeface.DEFAULT, CHIP_NAME_WEIGHT, false)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
    val caption =
        views.caption(if (card.note == HisNote.SAVE_FAILED) style.critical else style.muted).apply {
            text = cardCaption(context, card)
        }
    words.addView(name, LinearLayout.LayoutParams(WRAP, WRAP))
    words.addView(caption, LinearLayout.LayoutParams(WRAP, WRAP))
    row.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
    val dotsBox = if (dots == null) 0 else style.px(CARD_DOTS_DP)
    dots?.let { row.addView(it, LinearLayout.LayoutParams(dotsBox, dotsBox)) }
    column.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
    card.share?.let { share ->
        // sheet 2 M1: the bar runs under the name and caption column, not under the glyph
        val bar = KitShareBar(context, style, caption.text, style.background)
        bar.show(share)
        (bar.layoutParams as LinearLayout.LayoutParams).topMargin = pad
        words.addView(bar)
    }
    val contentDp = context.resources.configuration.screenWidthDp - 2 * AssistantGeometry.MARGIN_DP
    val wide = style.px(AssistantGeometry.bubbleMaxDp(contentDp))
    column.minimumWidth = wide // sheet 2 M1-M4: every card is 80 % of the content width, whatever its words
    name.maxWidth = wide - 2 * pad - box - style.px(CARD_GAP_DP) - dotsBox
    column.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    onTap?.let { tap -> column.setOnClickListener { tap() } } // opens the preview while the file is known (UX 18b)
    column.contentDescription = context.getString(R.string.app_assistant_file_card, card.name, caption.text)
    listOf(glyph, name, caption).forEach { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    return column
}

/** His card's caption: a note of a failed Save or Open, else `<done> of <total>`, else `<size> · <type>`. */
private fun cardCaption(
    context: Context,
    card: AssistantFileCard,
): String {
    val size = card.size?.let { Formatter.formatShortFileSize(context, it) }
    val done = card.done
    return when {
        card.note == HisNote.SAVE_FAILED -> {
            context.getString(R.string.app_assistant_file_save_failed)
        }

        card.note == HisNote.NO_APP -> {
            context.getString(R.string.app_assistant_file_no_app)
        }

        done != null && size != null -> {
            context.getString(R.string.app_assistant_file_progress, Formatter.formatShortFileSize(context, done), size)
        }

        size != null && card.type != null -> {
            context.getString(R.string.app_assistant_file_meta, size, card.type)
        }

        else -> {
            size ?: card.type.orEmpty()
        }
    }
}
