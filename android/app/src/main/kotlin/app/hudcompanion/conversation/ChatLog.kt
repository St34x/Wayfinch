// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkAgents
import app.hudcompanion.hermeslink.link.LinkReply
import app.hudcompanion.hermeslink.link.session.LinkSend
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The per-agent chat of this phone over its encrypted [ChatStore]: the one log of the process (built by [ChatEntry]),
 * fed by the conversation (his questions, every `msg.out` part, the server's lane refusals, the `welcome` agents) and
 * read by the chat screen and the voice chain through [view].
 *
 * Read API: [view] is a `StateFlow<ChatView>`: every message (oldest first), the agents with their unread counts and
 * whether they are writable, the home lane once known, the "earlier messages could not be read" mark. Collect it
 * from any scope; every value is complete. Calls: [asked] (the phone's own send, the only way a message is his),
 * [showing] (what the screen shows: clears those unread counts), [addressee] (the lane a new message goes to),
 * [clear] (his "Clear chat"), [update] (the settings), [unreadableShown]. All are non-blocking and safe from the
 * main thread: the store is written on its own writer thread, the latest state each time; only [load] reads the disk.
 *
 * Revocation: [wipe] is the store's step-5 hook ([ChatEntry]): it empties the view, destroys the key and deletes every
 * file in the same run; after it nothing is recorded or stored until [reopen] (a new link after a new enrolment).
 * Nothing else ever wipes: a lost connection, a refused or unmarked failure, a kill or an update keep every message.
 *
 * Reply notification (operator 2026-11-21): an agent's answer card that completes (its `final` part, the whole joined
 * text) while it is not looked at goes to [notice] once: not when its lane is on screen ([showing]) while the app is
 * in front ([ReplyNotice.inFront]), never for an agent switched off in the picker, never again for a replayed part.
 */
@Suppress("TooManyFunctions") // reason: the read API's calls, one per user or link event, plus three private steps
internal class ChatLog(
    private val store: ChatStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val writer: Executor = chatStoreWriter(),
    private val notice: ReplyNotice? = null,
) {
    private val lock = Any()
    private val queued = AtomicBoolean(false)
    private var book = ChatBook()
    private var welcome = LinkAgents()
    private var unreadable = false
    private var onScreen: ChatFilter? = null
    private var picked: String? = null
    private var closed = false
    private val shown = MutableStateFlow(ChatView())

    /** The chat as the screen shows it; see the class. */
    val view: StateFlow<ChatView> = shown

    /** Reads the store once (off the main thread): the stored chat, or an empty one with the unreadable mark. */
    fun load() {
        val read = store.load()
        synchronized(lock) {
            if (read is ChatRead.Loaded && !closed) book = read.book.pruned(clock())
            unreadable = read is ChatRead.SetAside
            publish()
        }
    }

    /** The lanes and names of the link's last `welcome`; a lane not in it is read-only. The picker keeps the list. */
    fun welcomed(agents: LinkAgents) {
        synchronized(lock) {
            welcome = agents
            publish()
        }
        change { it.listed(agents) }
    }

    /** The picker's switch of [lane] moved to [on] (a locked or unlisted one changes nothing). Sends nothing. */
    fun switched(
        lane: String,
        on: Boolean,
    ) {
        change { it.switched(lane, on) }
    }

    /** The agent picker was closed: the agents it listed are seen (their `New` mark clears). */
    fun pickerClosed() {
        change { it.pickerSeen() }
    }

    /**
     * His own message [text] to [lane] (null: the home lane), as the phone's send returned [sent]: listed as sent, or
     * as not sent when the phone refused the lane; nothing is listed when it did not go out at all (no link). The
     * listed message, or null.
     */
    fun asked(
        text: String,
        lane: String?,
        origin: ChatOrigin,
        sent: LinkSend,
    ): ChatMessage? {
        val (id, state) =
            when (sent) {
                is LinkSend.Sent -> sent.id to ChatState.SENT
                LinkSend.LaneNotEnrolled -> LOCAL + UUID.randomUUID() to ChatState.NOT_SENT
                LinkSend.NotConnected -> return null
            }
        val reason = NotSentReason.LANE_NOT_ENROLLED.takeIf { state == ChatState.NOT_SENT }
        val message = ChatMessage(id, clock(), true, lane, null, origin, text, null, state, reason)
        return message.takeIf { change { it.asked(message) } }
    }

    /**
     * His message [text] with [files] to [lane], listed at once under a local id while its files upload (attachments
     * UX step 8); the `msg.in` leaves only after the last `201` ([filesSent]). The listed message, or null (closed).
     */
    fun uploading(
        text: String,
        lane: String?,
        files: List<ChatFile>,
    ): ChatMessage? {
        val id = LOCAL + UUID.randomUUID()
        val message =
            ChatMessage(id, clock(), true, lane, null, ChatOrigin.TYPED, text, null, ChatState.UPLOADING, files = files)
        return message.takeIf { change { it.asked(message) } }
    }

    /** Retry of his message [id]: uploading again, the Not sent line goes. */
    fun uploadingAgain(id: String) {
        change { book -> book.marked(id) { it.copy(state = ChatState.UPLOADING, notSent = null) } }
    }

    /** An upload of his message [id] failed with [reason]: not sent, nothing left as `msg.in`. */
    fun uploadFailed(
        id: String,
        reason: NotSentReason,
    ) {
        change { it.refused(id, reason) }
    }

    /**
     * Every file of his message [id] is stored and its `msg.in` went as [sent]: listed under the `msg.in` id as sent
     * (a lane refusal names that id), or not sent when the phone refused the lane or no welcome was current.
     */
    fun filesSent(
        id: String,
        sent: LinkSend,
    ) {
        change { book -> book.marked(id) { it.sentAs(sent) } }
    }

    /** One `msg.out` part: joined per lane and `corr`, a replayed part listed once, labelled from server fields. */
    fun replied(reply: LinkReply) {
        val time = reply.ts?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: clock()
        var fresh = false
        val listed =
            change { now ->
                val name = ChatNames.label(reply.body.agent, welcome.names, reply.lane)
                val file = reply.body.file?.let(::chatFileOf)
                val body = reply.body
                val part = ChatPart(reply.id, reply.corr, reply.lane, name, body.text, body.final, time, file)
                now.replied(part) { lane -> onScreen?.shows(lane) == true }.also { fresh = it !== now }
            }
        if (listed && fresh && reply.body.final) announce(reply)
    }

    /** The answer card [reply] completed: to [notice] unless it is looked at now or its agent is switched off. */
    private fun announce(reply: LinkReply) {
        val sink = notice ?: return
        val card =
            synchronized(lock) { book.messages.lastOrNull { it.completes(reply) } }
                ?.takeIf { shown.value.shows(it.lane) } ?: return
        val looked = synchronized(lock) { onScreen?.shows(card.lane) == true }
        if (!looked || !sink.inFront()) sink.post(card)
    }

    /** An agent's answer card on the lane of [reply] that is complete and holds it (any, when it has no id). */
    private fun ChatMessage.completes(reply: LinkReply): Boolean =
        !mine && lane == reply.lane && state == ChatState.COMPLETE && reply.id.let { it == null || it in parts }

    /** The server refused one of his questions: it is marked not sent with the reason. */
    fun refused(refusal: LaneRefusal) {
        val reason = if (refusal.code == UNROUTED) NotSentReason.LANE_UNROUTED else NotSentReason.LANE_FORBIDDEN
        change { it.refused(refusal.id, reason) }
    }

    /** A download of the agent's file [fileId] answered `410`: its card says so from now on, after a restart too. */
    fun fileExpired(fileId: String) {
        change { it.fileExpired(fileId) }
    }

    /** The screen shows [filter] now (null: the chat is not on screen): the lanes it shows have nothing unread. */
    fun showing(filter: ChatFilter?) {
        synchronized(lock) {
            onScreen = filter
            if (filter is ChatFilter.Agent) picked = filter.lane
        }
        if (filter != null) change { it.seen(filter) }
    }

    /** The lane a new message typed in [filter] goes to: the picked agent's, or in All per the setting (null: home). */
    fun addressee(filter: ChatFilter): String? =
        synchronized(lock) {
            when (filter) {
                is ChatFilter.Agent -> filter.lane
                ChatFilter.All -> lastPicked(book.settings.allWritesTo)
            }
        }

    /** The lane a spoken question goes to, per the setting (null: the home lane). */
    fun voiceAddressee(): String? = synchronized(lock) { lastPicked(book.settings.voiceTo) }

    /** The agent picked last when [who] says so, unless its switch is off now (then the home agent: null). */
    private fun lastPicked(who: Addressee): String? =
        picked.takeIf { who == Addressee.LAST_PICKED }?.takeIf { shown.value.shows(it) }

    /** His "Clear chat": everything ([lane] null, the set-aside unreadable copies too) or one agent's messages. */
    fun clear(lane: String?) {
        if (change { it.cleared(lane) } && lane == null) writer.execute(store::dropSetAside)
    }

    /** New settings; a history rule applies at once (the default keeps everything). */
    fun update(settings: ChatSettings) {
        change { it.copy(settings = settings) }
    }

    /** The screen showed "Earlier messages could not be read" once. */
    fun unreadableShown() =
        synchronized(lock) {
            unreadable = false
            publish()
        }

    /** The revocation's wipe (step 5): the view empties, the key and every file go; true when nothing is left. */
    fun wipe(): Boolean {
        synchronized(lock) {
            closed = true
            book = ChatBook()
            welcome = LinkAgents()
            unreadable = false
            publish()
        }
        return store.wipe()
    }

    /** A new link after a new enrolment: the chat (empty after a wipe) records and stores again. */
    fun reopen() {
        synchronized(lock) {
            if (!closed) return
            closed = false
        }
        store.reopen()
    }

    /** Applies [edit] (and the history setting) unless closed, shows the result and queues one store write. */
    private fun change(edit: (ChatBook) -> ChatBook): Boolean {
        synchronized(lock) {
            if (closed) return false
            book = edit(book).pruned(clock())
            publish()
        }
        if (queued.compareAndSet(false, true)) writer.execute(::flush)
        return true
    }

    /** The writer's turn: the latest book, unless a wipe came first (the store refuses then too). */
    private fun flush() {
        queued.set(false)
        val latest = synchronized(lock) { book.takeUnless { closed } } ?: return
        store.save(latest)
    }

    private fun publish() {
        shown.value = ChatView.of(book, welcome, unreadable)
    }

    private companion object {
        const val LOCAL = "local-"
        const val UNROUTED = "lane_unrouted"
    }
}

/** The chat store's one writer thread (a daemon): every write runs there, in order, the latest state each time. */
internal fun chatStoreWriter(): Executor =
    Executors.newSingleThreadExecutor { Thread(it, "chat-store").apply { isDaemon = true } }

/** His question [id] changed by [edit] (an upload's turn: uploading, sent under its `msg.in` id, not sent). */
private fun ChatBook.marked(
    id: String,
    edit: (ChatMessage) -> ChatMessage,
): ChatBook = copy(messages = messages.map { if (it.mine && it.id == id) edit(it) else it })

/** His uploaded message after its `msg.in` went as [sent]: sent under that id, or not sent and why. */
private fun ChatMessage.sentAs(sent: LinkSend): ChatMessage =
    when (sent) {
        is LinkSend.Sent -> copy(id = sent.id, state = ChatState.SENT, notSent = null)
        LinkSend.LaneNotEnrolled -> copy(state = ChatState.NOT_SENT, notSent = NotSentReason.LANE_NOT_ENROLLED)
        LinkSend.NotConnected -> copy(state = ChatState.NOT_SENT, notSent = NotSentReason.NO_CONNECTION)
    }
