// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkAgents
import app.hudcompanion.hermeslink.link.LinkReply
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.session.LinkSend
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.LinkChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the conversation uses of the server link: exactly `state`, `messages`, `refusals`, `agents` and `send` of the
 * link facade, nothing of the planner, the session, the sequence floor or the device keys; and [chat], the process's
 * chat log the conversation records into (null: nothing is recorded, e.g. a test link).
 */
internal interface ConversationLink {
    val state: StateFlow<LinkStatus>

    /** Single-collector flows: the [ConversationController] is the only collector, for the life of the process. */
    val messages: Flow<MsgOutBody>
    val refusals: Flow<LaneRefusal>

    /** T1.455: [messages] with each frame's `corr` (the same single channel; the controller collects this one). */
    val replies: Flow<LinkReply> get() = messages.map { LinkReply(null, it) }

    /** The lanes and agent names of the last `welcome` (protocol level 2); none from a link that has no such flow. */
    val agents: StateFlow<LinkAgents> get() = NO_AGENTS

    /** The process's chat log ([ChatEntry]); null records nothing. */
    val chat: ChatLog? get() = null

    /** The `msg.in` id, or null when no welcome is current (nothing was sent). */
    fun send(text: String): String?

    /**
     * A typed `msg.in` to [lane] (null: the server's home lane). A link without lanes sends only to the home lane and
     * refuses any other before anything leaves.
     */
    fun sendTo(
        text: String,
        lane: String?,
    ): LinkSend =
        when (lane) {
            null -> send(text)?.let { LinkSend.Sent(it) } ?: LinkSend.NotConnected
            else -> LinkSend.LaneNotEnrolled
        }
}

/** The agents of a link that reports none. */
private val NO_AGENTS: StateFlow<LinkAgents> = MutableStateFlow(LinkAgents())

/** Where the [ConversationState] lives; the owner may keep it inside a larger state, as long as [update] is atomic. */
internal interface ConversationStore {
    val value: ConversationState

    fun update(change: (ConversationState) -> ConversationState)
}

/** A store of its own, for a screen that shows nothing but the conversation. */
internal class MemoryConversationStore : ConversationStore {
    private val shown = MutableStateFlow(ConversationState())

    val state: StateFlow<ConversationState> = shown

    override val value: ConversationState get() = shown.value

    override fun update(change: (ConversationState) -> ConversationState) = shown.update(change)
}

/** What the owner does beside the list. All three run on the conversation's scope, after the list changed. */
internal interface ConversationEvents {
    /** One `msg.out` text, already in the list (the owner draws it on the glasses). */
    fun answered(text: String)

    /** The device was revoked and the list is already empty (the owner clears the glasses page, ends the session). */
    fun revoked()

    /** The server link came up or dropped, once per change (T1.377b). */
    fun linkChanged(change: LinkChange)
}

/**
 * The spoken side of the conversation: the one [mic] owner (T1.430b) and the route of each `msg.out` by its `corr`
 * to the native AI window's spoken turn ([SpokenRoute], T1.452/T1.455). The default has no spoken turn.
 */
internal class ConversationVoice(
    val mic: MicLease = MicLease(),
    val route: (LinkReply) -> SpokenRoute = { SpokenRoute.NONE },
)

/**
 * The conversation over one server link at a time (T1.384a, moved out of the debug prototype): collects the link's
 * `messages`, `refusals`, `agents` and `state` once per link object from [scope], keeps the questions and answers of
 * this process in [store] (memory only, no count limit: this class writes no file, preference or log line), records
 * every question, every `msg.out` part, every lane refusal and the `welcome` agents into the link's [ChatLog] (the
 * encrypted per-agent chat, which stores them), and sends one `msg.in` at a time, to the lane of the chosen view.
 * While the [voice] mic is held by the native AI session (T1.430b, one mic owner, one spoken turn at a time) a typed
 * send is refused, so the next answer belongs to the spoken turn. On `Revoked` the list is cleared once and later
 * answers are dropped (the chat log is wiped by its own revocation hook); a new link object (a new enrolment after a
 * revocation) is a new identity: it starts not revoked and the chat log records again. The scope runs on the main
 * dispatcher.
 */
internal class ConversationController(
    private val store: ConversationStore,
    private val scope: CoroutineScope,
    private val events: ConversationEvents,
    private val voice: ConversationVoice = ConversationVoice(),
) {
    private val mic: MicLease get() = voice.mic

    /** The link whose flows are collected (once per link object; the caller's worker only). */
    private var collected: ConversationLink? = null

    /** T1.371: the link reached `REVOKED` (the identity is wiped); a new link after a new enrolment resets it. */
    val revoked: Boolean get() = store.value.revoked

    /** Starts collecting [bound]'s flows, once per link object; a second call with the same object does nothing. */
    fun attach(bound: ConversationLink) {
        if (bound === collected) return
        // T1.371 (R339-I8): a new link (a new enrolment after a revocation) is a new identity: not revoked
        if (collected != null) store.update { it.copy(revoked = false) }
        collected = bound
        val chat = bound.chat
        chat?.reopen() // a new link object is a non-revoked identity: a chat wiped by a revocation records again
        scope.launch {
            bound.replies.collect { m ->
                if (!store.value.revoked) {
                    chat?.replied(m)
                    routed(m)
                }
            }
        }
        scope.launch {
            bound.refusals.collect { r ->
                chat?.refused(r)
                store.update { it.refused(r) }
            }
        }
        scope.launch { bound.agents.collect { chat?.welcomed(it) } }
        scope.launch { bound.state.collect { linked(it) } }
    }

    /** The open spoken turn takes its own answer; a late spoken answer is listed only; a typed one is also drawn. */
    private fun routed(reply: LinkReply) {
        when (voice.route(reply)) {
            SpokenRoute.TURN -> Unit
            SpokenRoute.LATE -> store.update { it.answered(reply.body.text) }
            SpokenRoute.NONE -> answered(reply.body.text)
        }
    }

    /**
     * One typed `msg.in` over [via] to the agent of the view [to] (All: the addressee the chat's setting names, by
     * default the home lane), only while [ConversationState.canSend]; false: nothing was sent and nothing is queued.
     * The chat log lists it as sent, or as not sent when the phone refused the lane before any frame. [available] is
     * the owner's "there is a link" word.
     */
    fun send(
        text: String,
        available: Boolean,
        via: ConversationLink?,
        to: ChatFilter = ChatFilter.All,
    ): Boolean {
        if (via == null || mic.holder == MicOwner.NATIVE_AI || !store.value.canSend(text, available)) return false
        val chat = via.chat
        val lane = chat?.addressee(to) ?: (to as? ChatFilter.Agent)?.lane
        val sent = via.sendTo(text, lane)
        chat?.asked(text, lane, ChatOrigin.TYPED, sent)
        val id = (sent as? LinkSend.Sent)?.id
        if (id != null) store.update { it.asked(text, id) }
        return id != null
    }

    private fun answered(text: String) {
        store.update { it.answered(text) }
        events.answered(text)
    }

    /**
     * The link's status; the `Revoked` signal (an unmarked 403 is `ACCESS_DENIED`, never here) clears the list and
     * tells the owner once. The owner hears of a change of the connection last, and a watcher that throws changes
     * nothing of the clear (T1.377b I1).
     */
    private fun linked(status: LinkStatus) {
        val was = store.value.link.connected
        store.update { it.copy(link = status) }
        if (status.state == LinkState.REVOKED && !store.value.revoked) {
            store.update { it.revokedNow() }
            events.revoked()
        }
        if (status.connected != was) runCatching { events.linkChanged(LinkChange(status.connected, status.state)) }
    }
}
