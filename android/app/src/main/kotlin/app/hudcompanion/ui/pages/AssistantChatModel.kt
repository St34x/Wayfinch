// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.conversation.ChatAgent
import app.hudcompanion.conversation.ChatAuthor
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.conversation.ChatMessage
import app.hudcompanion.conversation.ChatState
import app.hudcompanion.conversation.ChatView
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.conversation.NotSentReason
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
 * server's list are on and how many are listed (null: no list known), the robot button's name.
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
) {
    /** Two or more agents: the chip; one agent: no chip and no drum. */
    val chip: Boolean get() = KitAgentDrum.shown(agents.size)

    /** The picked agent, or null while no agent is known. */
    val agent: ChatAgent? get() = agents.getOrNull(picked)

    /** The chip picks the chat it shows; without a chip the list shows everything. */
    val filter: ChatFilter get() = agent?.takeIf { chip }?.let { ChatFilter.Agent(it.lane) } ?: ChatFilter.All

    val empty: Boolean get() = items.isEmpty()

    /** Whether Send takes [typed] now: a link, an agent that takes messages, a text that is not only white space. */
    fun canSend(
        facts: AssistantFacts,
        typed: String,
    ): Boolean = writable && facts.conversation.canSend(typed, facts.available)
}

/** The tab for [facts] with the agent [wanted] last (null or switched off: the home agent, the first one on). */
internal fun assistantChatUi(
    facts: AssistantFacts,
    wanted: String?,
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
        )
    return base.copy(items = chatItems(facts.chat, facts.chat.shown(base.filter)))
}

/**
 * The list entries of [messages] (oldest first): his questions as bubbles, answers as cards, each with its label. The
 * last question carries Sent or Not sent; an earlier question that did not leave keeps its Not sent line (and Retry).
 */
internal fun chatItems(
    view: ChatView,
    messages: List<ChatMessage>,
): List<AssistantItem> {
    val lastQuestion = messages.indexOfLast { it.mine }
    return messages.mapIndexed { index, message ->
        val label = AssistantLabel(view.author(message), message.time)
        if (message.mine) {
            AssistantItem.Question(message.text, markerOf(message, index == lastQuestion), label)
        } else {
            AssistantItem.Answer(message.text, label)
        }
    }
}

private fun markerOf(
    question: ChatMessage,
    last: Boolean,
): AssistantMarker? =
    when {
        question.state == ChatState.NOT_SENT -> AssistantMarker.NotSent(notSentWords(question.notSent))
        last -> AssistantMarker.Sent
        else -> null
    }

/** Why a question did not leave, in the tab's words: the phone's own lane refusal reads as "not allowed". */
internal fun notSentWords(reason: NotSentReason?): RefusalWords =
    when (reason) {
        NotSentReason.LANE_UNROUTED -> RefusalWords.UNROUTED
        NotSentReason.LANE_FORBIDDEN, NotSentReason.LANE_NOT_ENROLLED -> RefusalWords.FORBIDDEN
        null -> RefusalWords.OTHER
    }
