// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import app.hudcompanion.R
import app.hudcompanion.conversation.DictationNotice
import app.hudcompanion.conversation.PhoneDictation
import app.hudcompanion.shell.kit.ComposerCap
import app.hudcompanion.shell.kit.KitAgentChip
import app.hudcompanion.shell.kit.KitAgentSpec
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitStyle
import kotlin.math.roundToInt

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val FULL_PERCENT = 100
private const val PERCENT = 100f
private const val MIC_AND_SEND = 2

/** The colour role of the mic glyph: the composer icon tint, the accent (listening) or critical red (refused). */
internal enum class MicInk { ICON, ACCENT, CRITICAL }

/**
 * How the composer's mic looks (operator 2026-11-21 20:02 / 20:04): [filled] while listening, with the soft alpha
 * [pulse] unless the system removes animations; its [ink]; [dim] (38 %, as Send): dead without a welcomed link or on
 * a read-only lane, and still taking a tap (its one short line) while the glasses hold the voice; the ONE short [line]
 * (a string id, 0 = no line); its accessible [name].
 */
internal data class MicLook(
    val filled: Boolean,
    val ink: MicInk,
    val dim: Boolean,
    val line: Int,
    val name: Int,
    val pulse: Boolean,
)

/** The look of a dictation [listening] with [notice] on a composer that is [ready]; [animate]: animations are on. */
internal fun micLook(
    listening: Boolean,
    notice: DictationNotice,
    ready: Boolean,
    animate: Boolean,
): MicLook {
    val line = if (listening) 0 else noticeText(notice)
    val ink =
        when {
            listening -> MicInk.ACCENT
            notice == DictationNotice.DENIED -> MicInk.CRITICAL
            else -> MicInk.ICON
        }
    val name = if (listening) R.string.app_assistant_mic_stop else R.string.app_assistant_mic
    return MicLook(listening, ink, dimmed(listening, notice, ready), line, name, listening && animate)
}

/** Dim (38 %): without a welcomed link or on a read-only lane (dead), or while the glasses hold the voice. */
private fun dimmed(
    listening: Boolean,
    notice: DictationNotice,
    ready: Boolean,
): Boolean = !listening && (!ready || notice == DictationNotice.HELD || notice == DictationNotice.BUSY)

/** The one short line of a [notice] (a string id, 0 = no line). */
private fun noticeText(notice: DictationNotice): Int =
    when (notice) {
        DictationNotice.DENIED -> R.string.app_assistant_mic_denied
        DictationNotice.UNAVAILABLE -> R.string.app_assistant_voice_unavailable
        DictationNotice.REFUSED -> R.string.app_assistant_voice_refused
        DictationNotice.BUSY -> R.string.app_assistant_voice_busy
        DictationNotice.NONE, DictationNotice.HELD -> 0
    }

/**
 * The composer's one notice line for [ui] and the mic's [look] and whether it is red: offline, then an agent this
 * phone cannot write to, then [tooLarge] (`Too large. The limit is <cap>.`, attachments UX step 7), then the mic's
 * line; null: no line.
 */
private fun noticeWords(
    context: Context,
    ui: AssistantChatUi,
    look: MicLook,
    tooLarge: Boolean,
): Pair<String, Boolean>? {
    val agent = ui.agent
    val cap = ui.uploadCap
    val readOnly = R.string.app_assistant_read_only
    val large = R.string.app_assistant_file_too_large
    return when {
        ui.offline -> context.getString(R.string.app_assistant_offline) to false
        agent != null && !ui.writable -> context.getString(readOnly, agent.displayName) to false
        tooLarge && cap != null -> context.getString(large, capText(context, cap)) to false
        look.line != 0 -> context.getString(look.line) to (look.ink == MicInk.CRITICAL)
        else -> null
    }
}

/**
 * The bottom of the chat (the operator's mockup v2 of 2026-11-15): the notice line (offline, an agent this phone
 * cannot write to, or the mic's one short line), the agent chip at the right in its band directly above the input
 * (from two agents on; one agent: no chip, nothing above Send), and the input full width between the 16 dp margins
 * with Send, the set's pixel paper plane, inside its right end and no panel behind it; once a dictation is bound
 * ([bind]), the mic sits inside the field left of Send (operator 2026-11-21 20:02, variant B). The hint names the
 * picked agent (`Message <agent>`). The field and its four icons are the calm chat composer look (I-118: 1 dp
 * outline, muted `composer_icon` tint). While the server takes files (`welcome.limits.maxUpload`) the attach glyph
 * sits inside the field's start and picked files show as chips in a row at the field's top (attachments sheet 1
 * frames 1 and 4).
 * Focus order: the attach glyph, the field, the chip, the mic, Send. The owner sets [onSend] (a tap on an enabled
 * Send) and [onChange] (every typed change).
 */
internal class AssistantComposer(
    private val context: Context,
    private val style: KitStyle,
    views: AssistantViews,
) {
    // the typed question stays out of the saved instance state (the system keeps that across process death)
    val entry =
        KitField(context, style, context.getString(R.string.app_assistant_hint), sensitive = true).apply {
            floatingLabel = false
            composerLook = true
        }
    val chip = KitAgentChip(context, style).apply { id = View.generateViewId() }
    private val send = FrameLayout(context).apply { id = View.generateViewId() }
    private val mic = FrameLayout(context).apply { id = View.generateViewId() }
    private val micGlyph = KitGlyph.MIC.drawable(style, style.composerIcon)
    private val micIcon = View(context).apply { background = micGlyph }
    private val expandIcon = View(context).apply { background = KitGlyph.EXPAND.drawable(style, style.composerIcon) }
    private val expandButton =
        FrameLayout(context).apply {
            id = View.generateViewId()
            visibility = View.GONE
        }
    private val settings = ComposerLimits.store(context)
    private var expandAllowed = true
    private val trailing = LinearLayout(context).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    private val notice = views.offlineCaption()
    private var dictation: PhoneDictation? = null
    private var pulse: ObjectAnimator? = null
    private var ready = false
    private var shown: AssistantChatUi? = null
    private var files = PendingFiles()

    /** The attach glyph at the field's start and the pending file chips at its top (attachments sheet 1). */
    val attach = AssistantAttach(context, style, views)

    /** The files picked and not sent yet, in the order he picked them. */
    val pending: List<PendingFile> get() = files.files

    var onSend: () -> Unit = {}
    var onChange: () -> Unit = {}

    /** A tap on the expand glyph: the owner opens the full-screen editor ([AssistantEditor]). */
    var onExpand: () -> Unit = {}

    /** The settings now allow the expand glyph and the editor (`ui.composer_expand`, read at the last layout pass). */
    val expandOn: Boolean get() = expandAllowed

    /** The notice, the chip band and the field, to add under the message list. */
    val view: View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val margin = style.px(AssistantGeometry.MARGIN_DP)
            addView(notice, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(margin, 0, margin, 0) })
            val chipAt =
                LinearLayout.LayoutParams(WRAP, WRAP).apply {
                    gravity = Gravity.END
                    marginEnd = margin
                }
            addView(chip, chipAt)
            val below = style.px(AssistantGeometry.COMPOSER_BOTTOM_DP)
            addView(entry, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(margin, 0, margin, below) })
        }

    /** The typed text. */
    val text: String get() = entry.value

    /**
     * Empties the field after his message is listed: the text, the pending chips (they are his file cards now) and
     * the too-large line; the field is 56 dp again (attachments UX step 8).
     */
    fun clear() {
        entry.input.text.clear()
        if (files.tooLarge || files.files.isNotEmpty()) {
            files = PendingFiles()
            attach.draw(files.files, ready)
            drawMic(announce = false)
        }
    }

    init {
        val plane = style.px(AssistantGeometry.SEND_GLYPH_DP)
        send.contentDescription = context.getString(R.string.app_assistant_send)
        button(send)
        send.addView(
            View(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = KitGlyph.SEND.drawable(style, style.composerIcon).apply { wholePixels = true }
            },
            FrameLayout.LayoutParams(plane, plane, Gravity.CENTER),
        )
        send.setOnClickListener {
            if (send.isEnabled) {
                dictation?.takeIf { it.listening }?.stopForSend()
                onSend()
            }
        }
        button(mic)
        micIcon.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        mic.addView(micIcon, FrameLayout.LayoutParams(plane, plane, Gravity.CENTER))
        mic.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        mic.visibility = View.GONE
        val box = style.px(AssistantGeometry.SEND_DP)
        trailing.addView(mic, LinearLayout.LayoutParams(box, box))
        trailing.addView(send, LinearLayout.LayoutParams(box, box))
        entry.trailing = trailing
        entry.topRow = attach.row
        entry.maxTextPx = Int.MAX_VALUE // a message field: it grows to the cap `fit` sets, then scrolls inside
        button(expandButton)
        expandButton.contentDescription = context.getString(R.string.app_assistant_expand)
        expandIcon.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        expandButton.addView(expandIcon, FrameLayout.LayoutParams(plane, plane, Gravity.CENTER))
        expandButton.setOnClickListener { onExpand() }
        entry.onChange = { onChange() }
        attach.onRemove = { uri ->
            files = files.removed(uri)
            attach.draw(files.files, ready)
            drawMic(announce = false)
            onChange() // Send dims again with no chip and no text
        }
        expandButton.accessibilityTraversalAfter = entry.input.id // spec 9: the glyph follows the field
        chip.accessibilityTraversalAfter = expandButton.id
        send.accessibilityTraversalAfter = chip.id
    }

    /**
     * Sets the text region's cap for [roomPx], the space between the app bar and the keyboard (the bottom bar with no
     * keyboard): `ui.composer_max_lines` and `ui.composer_max_share` through [ComposerCap.capDp], with the agent chip
     * band and the pinned file row as the rest of the block. The owner calls it after every layout pass of the page;
     * it writes only a changed value, so the next pass ends it. `ui.composer_expand` off: no glyph and no editor.
     */
    fun fit(roomPx: Int) {
        if (roomPx <= 0) return
        val limits = ComposerLimits.read(settings)
        val density = context.resources.displayMetrics.density
        val band = if (chip.visibility == View.VISIBLE) chip.height else 0
        val pinned = if (attach.row.visibility == View.VISIBLE) attach.row.height else 0
        val aboveDp = ((band + pinned) / density).roundToInt() + AssistantGeometry.COMPOSER_BOTTOM_DP
        val lineDp = (style.spPx(ComposerCap.LINE_DP) / density).roundToInt()
        val roomDp = (roomPx / density).roundToInt()
        val cap = ComposerCap.capDp(limits.maxLines to limits.maxShare, roomDp, aboveDp, lineDp)
        entry.maxTextPx = cap?.let { style.px(it) } ?: Int.MAX_VALUE
        expandAllowed = limits.expand
        entry.expand = if (limits.expand) expandButton else null
    }

    /**
     * The picker returned [file] (null: nothing readable): a chip, or nothing for a file already there, or the one
     * line `Too large. The limit is <cap>.` when its known size passes the server's cap; TalkBack hears `Added <name>`.
     */
    fun picked(file: PendingFile?) {
        val before = files.files.size
        files = files.picked(file, shown?.uploadCap)
        attach.draw(files.files, ready)
        if (file != null && files.files.size > before) attach.announceAdded(file)
        drawMic(announce = false)
        onChange() // Send turns on with a file and no text (attachments UX step 3)
    }

    /**
     * Shows the mic left of Send and drives it with [phone] (from DICT-2's `DictationWiring.build`): a tap starts or
     * stops it, Send while it listens stops it first, every change of the dictation redraws the mic.
     */
    fun bind(phone: PhoneDictation) {
        dictation = phone
        mic.setOnClickListener { if (mic.isEnabled) phone.tap() }
        phone.onChange = { drawMic(announce = true) }
        entry.trailingSlots = MIC_AND_SEND
        entry.trailing = trailing
        mic.visibility = View.VISIBLE
        mic.accessibilityTraversalAfter = chip.id
        send.accessibilityTraversalAfter = mic.id
        drawMic(announce = false)
    }

    /** Draws [ui]: the notice, the chip, the hint naming the picked agent, the field, the mic and Send on or off. */
    fun show(
        ui: AssistantChatUi,
        sendable: Boolean,
    ) {
        shown = ui
        ready = !ui.offline && ui.writable
        chip.spec = KitAgentSpec(ui.agents.map { it.displayName }, ui.picked)
        entry.labelView.text =
            ui.agent?.let { context.getString(R.string.app_assistant_hint_agent, it.displayName) }
                ?: context.getString(R.string.app_assistant_hint)
        entry.input.isEnabled = ui.writable
        send.isEnabled = sendable
        send.alpha = (if (sendable) FULL_PERCENT else AssistantGeometry.SEND_DISABLED_PERCENT) / PERCENT
        // the paperclip only while the server takes files (`welcome.limits.maxUpload`); else the field is unchanged
        val clip = attach.button.takeIf { ui.uploadCap != null }
        if (entry.leading !== clip) entry.leading = clip
        entry.input.accessibilityTraversalAfter = if (clip != null) clip.id else View.NO_ID
        attach.draw(files.files, ready)
        drawMic(announce = false)
    }

    private fun button(control: FrameLayout) {
        control.background = style.ripple()
        control.foreground = style.focusRing(style.px(AssistantGeometry.BUBBLE_RADIUS_DP).toFloat())
        control.isFocusable = true
    }

    /** The mic in the dictation's state, then the one notice line. */
    private fun drawMic(announce: Boolean) {
        val phone = dictation
        val motion = ValueAnimator.areAnimatorsEnabled() // false at scale 0 ('remove animations'): a static glyph
        val look = micLook(phone?.listening == true, phone?.notice ?: DictationNotice.NONE, ready, motion)
        if (phone != null) {
            micGlyph.filled = look.filled
            micGlyph.setTint(inkOf(look.ink))
            mic.isEnabled = look.filled || ready // dim while the glasses hold the voice, yet a tap shows its line
            mic.alpha = (if (look.dim) AssistantGeometry.SEND_DISABLED_PERCENT else FULL_PERCENT) / PERCENT
            mic.contentDescription = context.getString(look.name)
            entry.active = look.filled
            pulse(look.pulse)
            if (announce) {
                val said = if (look.filled) R.string.app_assistant_listening else R.string.app_assistant_stopped
                ViewCompat.setStateDescription(mic, context.getString(said))
            }
        }
        noticeLine(look)
    }

    /** One line at most: offline or read-only first (as before), the too-large line, else the mic's (red: refused). */
    private fun noticeLine(look: MicLook) {
        val ui = shown ?: return
        val words = noticeWords(context, ui, look, files.tooLarge)
        notice.text = words?.first
        notice.setTextColor(if (words?.second == true) style.critical else style.muted)
        notice.visibility = if (words != null) View.VISIBLE else View.GONE
    }

    private fun inkOf(ink: MicInk): Int =
        when (ink) {
            MicInk.ICON -> style.composerIcon
            MicInk.ACCENT -> style.accent
            MicInk.CRITICAL -> style.critical
        }

    /** The soft alpha pulse of the glyph itself: the platform's medium animation time and default interpolator. */
    private fun pulse(on: Boolean) {
        if (on && pulse == null) {
            val low = AssistantGeometry.SEND_DISABLED_PERCENT / PERCENT
            pulse =
                ObjectAnimator.ofFloat(micIcon, View.ALPHA, 1f, low).apply {
                    duration = context.resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
        } else if (!on) {
            pulse?.cancel()
            pulse = null
            micIcon.alpha = 1f
        }
    }
}
