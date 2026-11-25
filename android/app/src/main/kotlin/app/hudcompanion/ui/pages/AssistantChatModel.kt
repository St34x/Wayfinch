// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.conversation.ChatAgent
import app.hudcompanion.conversation.ChatAuthor
import app.hudcompanion.conversation.ChatFile
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.conversation.ChatMessage
import app.hudcompanion.conversation.ChatState
import app.hudcompanion.conversation.ChatView
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.conversation.NotSentReason
import app.hudcompanion.conversation.UploadShare
import app.hudcompanion.shell.kit.KitAgentDrum

/**
 * What the Assistant tab reads of its owner: the per-agent [chat] of the encrypted store, the [conversation]'s link
 * state (whether a text can leave now) and [available], the owner's "there is a link" word.
 */
internal data class AssistantFacts(
    val chat: ChatView = ChatView(),
    val conversation: ConversationState = ConversationState(),
    val available: Boolean = false,
)

/** The label line of a list entry (spec section 5): who wrote it and when (epoch ms). */
internal data class AssistantLabel(
    val author: ChatAuthor,
    val time: Long,
)

/**
 * The Assistant tab with the agent chip (mockup v2, operator decisions of 2026-11-15): the [items] of the shown view,
 * the [agents] of the drum (the switched-on ones of the agent picker, home first) and the [picked] one (the home agent
 * when the agent he picked is switched off), [offline] (no text can leave), [writable] (the picked agent takes messages
 * from this phone) and the start-up mark [earlierUnreadable]. [otherUnread]: another agent than the picked one has
 * unread answers (the chip's dot; its look waits for a reference). [switchedOn] and [listed]: how many agents of the
 * server's list are on and how many are listed (null: no list known), the robot button's name. [uploadCap]: the
 * server's `welcome.limits.maxUpload` (null: it takes no files, no attach glyph; 0: no cap of its own).
 */
internal data class AssistantChatUi(
    val items: List<AssistantItem>,
    val agents: List<ChatAgent>,
    val picked: Int,
    val offline: Boolean,
    val writable: Boolean,
    val earlierUnreadable: Boolean,
    val otherUnread: Boolean,
    val switchedOn: Int? = null,
    val listed: Int? = null,
    val uploadCap: Long? = null,
) {
    /** Two or more agents: the chip; one agent: no chip and no drum. */
    val chip: Boolean get() = KitAgentDrum.shown(agents.size)

    /** The picked agent, or null while no agent is known. */
    val agent: ChatAgent? get() = agents.getOrNull(picked)

    /** The chip picks the chat it shows; without a chip the list shows everything. */
    val filter: ChatFilter get() = agent?.takeIf { chip }?.let { ChatFilter.Agent(it.lane) } ?: ChatFilter.All

    val empty: Boolean get() = items.isEmpty()

    /**
     * Whether Send takes [typed] with [files] pending now: a link, an agent that takes messages, and a text that is
     * not only white space or at least one file (a message may be files only, attachments UX step 3).
     */
    fun canSend(
        facts: AssistantFacts,
        typed: String,
        files: Int = 0,
    ): Boolean {
        val conversation = facts.conversation
        val open = conversation.linkOpen(facts.available)
        return writable && (conversation.canSend(typed, facts.available) || (files > 0 && open))
    }
}

/**
 * The tab for [facts] with the agent [wanted] last (null or switched off: the home agent, the first one on); the
 * agent's files become cards through [agentFile] (the screen adds what runs on them and whether they are on the phone).
 */
internal fun assistantChatUi(
    facts: AssistantFacts,
    wanted: String?,
    agentFile: (ChatFile) -> AgentFileCard? = { agentFileCard(it, run = null, onPhone = false) },
): AssistantChatUi {
    val agents = facts.chat.drum
    val picked = agents.indexOfFirst { it.lane == wanted }.coerceAtLeast(0)
    val counts = facts.chat.picker?.count
    val base =
        AssistantChatUi(
            items = emptyList(),
            agents = agents,
            picked = picked,
            offline = !facts.conversation.linkOpen(facts.available),
            writable = agents.getOrNull(picked)?.writable != false,
            earlierUnreadable = facts.chat.earlierUnreadable,
            otherUnread = agents.withIndex().any { (index, agent) -> index != picked && agent.unread > 0 },
            switchedOn = counts?.first,
            listed = counts?.second,
            uploadCap = facts.chat.uploadCap,
        )
    val items = chatItems(facts.chat, facts.chat.shown(base.filter), facts.conversation.uploads, agentFile)
    return base.copy(items = items)
}

/**
 * The list entries of [messages] (oldest first): his questions as bubbles, answers as cards, each with its label. The
 * last question carries Sent or Not sent; an earlier question that did not leave keeps its Not sent line (and Retry).
 * His files are cards under his bubble; [uploads] is the running upload of a message by its id (the card's bar); a
 * message still uploading has no marker yet. The agent's files are [agentFile] cards under the answer's caption.
 */
internal fun chatItems(
    view: ChatView,
    messages: List<ChatMessage>,
    uploads: Map<String, UploadShare> = emptyMap(),
    agentFile: (ChatFile) -> AgentFileCard? = { agentFileCard(it, run = null, onPhone = false) },
): List<AssistantItem> {
    val lastQuestion = messages.indexOfLast { it.mine }
    return messages.mapIndexed { index, message ->
        val label = AssistantLabel(view.author(message), message.time)
        if (message.mine) {
            val marker = markerOf(message, index == lastQuestion)
            val cards = fileCards(message.files, uploads[message.id])
            AssistantItem.Question(message.text, marker, label, message.id, cards)
        } else {
            AssistantItem.Answer(message.text, label, message.files.mapNotNull(agentFile))
        }
    }
}

private fun markerOf(
    question: ChatMessage,
    last: Boolean,
): AssistantMarker? =
    when {
        question.state == ChatState.UPLOADING -> null
        question.state == ChatState.NOT_SENT -> AssistantMarker.NotSent(notSentWords(question.notSent))
        last -> AssistantMarker.Sent
        else -> null
    }

/** Why a question did not leave, in the tab's words: the phone's own lane refusal reads as "not allowed". */
internal fun notSentWords(reason: NotSentReason?): RefusalWords =
    when (reason) {
        NotSentReason.LANE_UNROUTED -> RefusalWords.UNROUTED
        NotSentReason.LANE_FORBIDDEN, NotSentReason.LANE_NOT_ENROLLED -> RefusalWords.FORBIDDEN
        NotSentReason.NO_CONNECTION -> RefusalWords.NO_CONNECTION
        NotSentReason.FILE_TOO_LARGE -> RefusalWords.TOO_LARGE
        NotSentReason.SERVER_FULL -> RefusalWords.SERVER_FULL
        NotSentReason.UPLOAD_FAILED -> RefusalWords.UPLOAD_FAILED
        NotSentReason.FILE_GONE -> RefusalWords.FILE_GONE
        null -> RefusalWords.OTHER
    }
