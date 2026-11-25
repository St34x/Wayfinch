// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.hudcompanion.R
import app.hudcompanion.conversation.ChatAuthor
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.conversation.PhoneDictation
import app.hudcompanion.hermeslink.link.files.DownloadFailure
import app.hudcompanion.hermeslink.link.files.DownloadResult
import app.hudcompanion.hermeslink.link.files.UploadSource
import app.hudcompanion.shell.kit.AppBarAction
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.weather.MicAsk
import java.io.File
import java.util.Date

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** What the Assistant tab asks of its owner (the variant's feed). */
internal interface AssistantHost {
    /** One typed [text] to the agent of the view [to] (All: the home agent); true = it left as a `msg.in`. */
    fun send(
        text: String,
        to: ChatFilter,
    ): Boolean

    /** The view on screen now (null: the tab is not shown); the answers it shows count as read. */
    fun showing(filter: ChatFilter?)

    /** The agent picker's switch of [lane] moved to [on]: it is stored (nothing is sent). */
    fun switched(
        lane: String,
        on: Boolean,
    )

    /** The agent picker closed: the agents it listed are seen, their `New` mark clears. */
    fun pickerClosed()

    /**
     * His [text] (may be empty) with [files] to the agent of the view [to]: listed at once with his file cards, the
     * files uploaded, then one `msg.in`; true = it is listed. A host without a link takes no files.
     */
    fun sendFiles(
        text: String,
        files: List<UploadSource>,
        to: ChatFilter,
    ): Boolean = false

    /** Retry of his not-sent message [id] with files (the missing files again, then one `msg.in`). */
    fun retryFiles(id: String): Boolean = false

    /** The agent's file [fileId] in the received cache now, or null (not on the phone); reads one file entry. */
    fun keptFile(fileId: String): File? = null

    /**
     * The agent's file [fileId] on the phone, downloaded first when it is not ([progress]: the bytes so far); a `410`
     * marks its cards expired. Blocking: called off the main thread. A host without a link has none to download.
     */
    fun fetchFile(
        fileId: String,
        progress: (Long) -> Unit,
    ): DownloadResult = DownloadResult.Failed(DownloadFailure.NO_CONNECTION)

    /** One count line of the tab for the app log (the editor's expand / collapse: counts only, never his text). */
    fun trace(line: String) = Unit
}

/**
 * The Assistant tab's one dictation (a [PhoneDictation], bound by [AssistantScreen.dictate]) and the routing of
 * the shell's callbacks into it: Android's answer to the microphone dialog goes to [permission] (Allow starts the
 * dictation of that tap with no second tap), [away] (the activity stops or is rebuilt, another tab opens) stops a
 * running dictation and releases its recorder in that callback. Nothing here starts a dictation: only the mic tap does.
 */
internal class AssistantMic {
    /** The bound dictation; null until the owner binds one (the mic stays hidden until then). */
    var phone: PhoneDictation? = null

    /** Android's answer to a permission dialog; only the microphone's answer reaches the dictation. */
    fun permission(
        permissions: Array<out String>,
        results: IntArray,
    ) {
        val at = permissions.indexOf(MicAsk.PERMISSION)
        if (at < 0 || at >= results.size) return
        phone?.permission(results[at] == PackageManager.PERMISSION_GRANTED)
    }

    /** The chat left the screen: a running dictation stops here, the recorder is released and the text stays. */
    fun away() {
        phone?.takeIf { it.listening }?.background()
    }
}

/**
 * PS-30 Assistant, the chat (spec assistant-chat section 5; the operator's mockup v2 of 2026-11-15): the messages of
 * the picked agent's chat from the encrypted store (oldest first; his questions as end-aligned bubbles with Sent or
 * Not sent and Retry, answers as full-width cards, each with its label line `<who> · <hh:mm>`; spoken turns the store
 * holds are listed the same way), the empty state, and the [AssistantComposer] with the agent chip. The chip picks
 * both the agent he writes to and the chat shown; one agent: no chip, everything is shown and a text goes to the home
 * agent. The list keeps its distance from the bottom across a redraw, so older pages put on top do not move it; a
 * new newest message (or another agent) scrolls to the bottom. The owner calls [render] on every change. The mic is
 * the owner's to bind ([dictate]); the owner forwards its stop, destroy and permission callbacks ([away] and
 * [permission]), and leaving the tab stops a running dictation too.
 */
@Suppress("TooManyFunctions") // reason: the three mic entry points of the owner are one function each
internal class AssistantScreen(
    private val context: Context,
    private val style: KitStyle,
    private val host: AssistantHost,
) {
    private val frame =
        PageFrame(
            context,
            style,
            context.getString(R.string.app_assistant_title),
            action = AppBarAction(KitGlyph.ROBOT, context.getString(R.string.app_agents_title), ::openPicker),
        )
    private val views = AssistantViews(context, style)
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val composer = AssistantComposer(context, style, views)
    private val editor = AssistantEditor(context, style, host::trace) // its two count lines go to the owner's log
    private val mic = AssistantMic()
    private val agentFiles =
        AgentFiles(context, style, views, host) {
            (context as? Activity)?.findViewById<ViewGroup>(android.R.id.content)
        }
    private val picks = FilePicks()
    private var facts = AssistantFacts()
    private var wanted: String? = null
    private var ui = assistantChatUi(facts, wanted, agentFiles::card)
    private var newest: Pair<ChatFilter, String?>? = null
    private var sheet: KitSheet? = null

    /** The open agent picker sheet, or null: the robot button's sheet, for the instrumented tests of the picker. */
    internal val agentSheet: KitSheet? get() = sheet

    /** Starts [Intent] for a result: the owner's system file picker (the attach glyph); the answer goes to [picked]. */
    var onAttach: (Intent) -> Unit = {}

    /** Starts [Intent] for a result: the system 'save as' of a file card's Save; the answer goes to [saved]. */
    var onSave: (Intent) -> Unit
        get() = agentFiles.onSave
        set(value) {
            agentFiles.onSave = value
        }

    /** The page: the frame, with the chip's strip layer over it. */
    val root: FrameLayout = FrameLayout(context)

    init {
        frame.addBlock(list)
        frame.addView(composer.view, LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(frame, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(composer.chip.layer, FrameLayout.LayoutParams(MATCH, MATCH))
        composer.onSend = {
            if (send(composer.text, composer.pending)) {
                composer.clear()
                refresh()
                editor.close() // Send from the editor: it closes, the field is empty and 56 dp again
            }
        }
        composer.onChange = { refresh() }
        composer.onExpand = ::openEditor
        frame.addOnLayoutChangeListener { page, _, _, _, _, _, _, _, _ ->
            // the cap follows every layout pass: the room is what lies under the app bar, inside the insets
            composer.fit(page.height - page.paddingTop - page.paddingBottom - frame.appBar.height)
        }
        composer.attach.onAttach = { onAttach(attachIntent()) }
        composer.chip.onPick = { index ->
            wanted = ui.agents.getOrNull(index)?.lane
            render(facts)
            host.showing(ui.filter)
        }
        root.addOnAttachStateChangeListener(onScreen())
        agentFiles.redraw = { render(facts) }
        render(facts)
    }

    /** The three-dots menu of the agent's file cards, for the instrumented tests of its look. */
    internal val fileMenu: AgentFileMenu get() = agentFiles.menu

    /** The tab on screen tells the owner which chat it shows (its answers count as read); off screen, none. */
    private fun onScreen(): View.OnAttachStateChangeListener {
        val listener =
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    host.showing(ui.filter)
                }

                override fun onViewDetachedFromWindow(view: View) {
                    // the page goes away (rebuild, tab, revoke): the editor too, once this detach pass is over (a
                    // view removed inside the pass crashes the platform's detach loop with a null child)
                    Handler(Looper.getMainLooper()).post { editor.close() }
                    sheet?.dismiss()
                    mic.away() // another tab opened: a dictation stops and its recorder is released here
                    host.showing(null)
                }
            }
        return listener
    }

    /**
     * Shows and drives the mic: [build] turns the composer's input into the dictation (the owner's
     * `DictationWiring.build`), [AssistantComposer.bind] draws it; called once by the owner.
     */
    fun dictate(build: (EditText) -> PhoneDictation) {
        val phone = build(composer.entry.input)
        mic.phone = phone
        composer.bind(phone)
    }

    /** Android's answer to a permission dialog of this activity, for the mic ([AssistantMic.permission]). */
    fun permission(
        permissions: Array<out String>,
        results: IntArray,
    ) = mic.permission(permissions, results)

    /** The activity stops or is destroyed: a running dictation stops in this call ([AssistantMic.away]). */
    fun away() = mic.away()

    /** The system file picker returned [uri] (null: nothing): its name and size become a pending chip (composer). */
    fun picked(uri: Uri?) = composer.picked(uri?.let { readPick(context.contentResolver, it) })

    /** The system 'save as' came back with [uri] (null: he cancelled): the file goes there and nowhere else. */
    fun saved(uri: Uri?) = agentFiles.saved(uri)

    /** The link reported `Revoked`: the editor closes and his text and chips go with the store (spec 3, step 17). */
    private fun wiped() {
        editor.close()
        agentFiles.preview.close() // the files go with the store: a preview open on one closes
        composer.clear()
    }

    /** The expand glyph: the one field moves into the full-screen editor titled with the agent (spec 3, step 9). */
    private fun openEditor() {
        if (!composer.expandOn || editor.isOpen) return
        val title =
            ui.agent?.let { context.getString(R.string.app_assistant_hint_agent, it.displayName) }
                ?: context.getString(R.string.app_assistant_hint)
        editor.open(composer.entry, composer.view as ViewGroup, title)
    }

    /** The robot button: opens the agent picker over the chat; the chat redraws when the sheet has closed. */
    private fun openPicker() {
        if (sheet != null) return
        val picker = AgentPickerSheet(context, style, views, host)
        sheet =
            picker.show(facts, ui.offline) {
                sheet = null
                render(facts)
                host.showing(ui.filter)
            }
    }

    /** The robot button's name: `Agents, <n> of <m> on`, plain `Agents` while no list is known. */
    private fun agentsButtonName(): String =
        ui.switchedOn
            ?.let { context.getString(R.string.app_agents_button, it, ui.listed) }
            ?: context.getString(R.string.app_agents_title)

    /** Draws [now]; while the agent picker is open the chat behind it is not redrawn, it follows when it closes. */
    fun render(now: AssistantFacts) {
        facts = now
        if (now.conversation.revoked) wiped()
        if (sheet != null) return
        ui = assistantChatUi(now, wanted, agentFiles::card)
        frame.appBar.actionButton?.contentDescription = agentsButtonName()
        val column = frame.scroll.getChildAt(0)
        val fromBottom = column.height - frame.scroll.scrollY
        val shown = now.chat.shown(ui.filter)
        val last = ui.filter to shown.lastOrNull()?.id
        val toNewest = last != newest
        newest = last
        list.removeAllViews()
        if (ui.earlierUnreadable) {
            list.addView(views.caption(style.muted).apply { setText(R.string.app_assistant_earlier_unreadable) })
        }
        if (ui.empty) list.addView(views.empty())
        ui.items.forEachIndexed { index, item -> list.addView(row(item, ui.items.getOrNull(index - 1))) }
        refresh()
        frame.scroll.post { frame.scroll.scrollTo(0, if (toNewest) column.height else column.height - fromBottom) }
    }

    private fun row(
        item: AssistantItem,
        previous: AssistantItem?,
    ): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val mine = item is AssistantItem.Question
            labelOf(item)?.let { addView(labelLine(it, mine), LinearLayout.LayoutParams(MATCH, WRAP)) }
            when (item) {
                is AssistantItem.Answer -> {
                    addView(views.answerCard(item.text, item.files.map { agentFiles.row(it, ui.offline) }))
                }

                is AssistantItem.Question -> {
                    if (item.text.isNotEmpty() || item.files.isEmpty()) addView(views.bubble(item.text), end())
                    item.files.forEach { card ->
                        val gap = LinearLayout.LayoutParams(WRAP, WRAP)
                        gap.gravity = Gravity.END
                        gap.topMargin = style.px(AssistantGeometry.FILE_GAP_DP)
                        val his = agentFiles.his(card, picks.sourceOf(card.name, card.size))
                        val dots = agentFiles.hisDots(his)
                        val shown = hisFileCard(context, style, views, his, dots, agentFiles.hisTap(his))
                        addView(shown, gap)
                    }
                    item.marker?.let { addView(views.marker(it) { retry(item) }, end()) }
                }
            }
            layoutParams =
                LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = style.px(gapAboveDp(previous, item)) }
        }

    /** The label line: `You · 14:02` above his own message, `<agent> · 14:02` above an answer. */
    private fun labelLine(
        label: AssistantLabel,
        mine: Boolean,
    ): View {
        val who =
            when (val author = label.author) {
                is ChatAuthor.You -> context.getString(R.string.app_assistant_you)
                is ChatAuthor.Agent -> author.name
            }
        val time = DateFormat.getTimeFormat(context).format(Date(label.time))
        return views.caption(style.muted).apply {
            text = context.getString(R.string.app_assistant_label, who, time)
            gravity = if (mine) Gravity.END else Gravity.START
            setPadding(0, 0, 0, style.px(AssistantGeometry.MARKER_GAP_DP))
        }
    }

    private fun labelOf(item: AssistantItem): AssistantLabel? =
        when (item) {
            is AssistantItem.Answer -> item.label
            is AssistantItem.Question -> item.label
        }

    private fun end() = LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.END }

    /**
     * Sends [text] with the pending [files] to the picked agent (or the home agent without a chip) when Send may take
     * it; with files the message goes through the host's upload ([AssistantHost.sendFiles]); true = it is listed.
     */
    private fun send(
        text: String,
        files: List<PendingFile> = emptyList(),
    ): Boolean {
        if (!ui.canSend(facts, text, files.size)) return false
        return if (files.isEmpty()) {
            host.send(text, ui.filter)
        } else {
            val listed = host.sendFiles(text, files.map { uploadSource(context.contentResolver, it) }, ui.filter)
            if (listed) picks.remember(files)
            listed
        }
    }

    /** Retry under a Not sent line: a message with files retries its upload by id, a text is sent again. */
    private fun retry(item: AssistantItem.Question) {
        val id = item.id
        if (item.files.isNotEmpty() && id != null) host.retryFiles(id) else send(item.text)
    }

    private fun refresh() = composer.show(ui, ui.canSend(facts, composer.text, composer.pending.size))
}

/** PS-30 Assistant, a top-level page (the bottom bar below it). */
internal object AssistantPage {
    /** The chat over [host]; the owner renders every change of its facts into it (the shell's variant feed). */
    fun create(
        context: Context,
        style: KitStyle,
        host: AssistantHost,
    ): AssistantScreen = AssistantScreen(context, style, host)
}
