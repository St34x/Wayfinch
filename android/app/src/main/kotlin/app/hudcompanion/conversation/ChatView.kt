// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkAgents

/** The name label of an answer, from server-written fields only, never from the text. */
internal object ChatNames {
    /** The protocol's profile name rule (`$defs/profile`): no control, bidi or upper-case character, at most 64. */
    private val PROFILE = Regex("[a-z0-9][a-z0-9_-]{0,63}")

    /**
     * The `msg.out.agent` [agent] when it is a profile name, else the `welcome.agents` profile of [lane] in [names]
     * when it is one, else the [lane] itself.
     */
    fun label(
        agent: String?,
        names: Map<String, String>,
        lane: String,
    ): String = agent?.takeIf(PROFILE::matches) ?: names[lane]?.takeIf(PROFILE::matches) ?: lane
}

/**
 * What the chat screen and the voice chain read ([ChatLog.view]): [messages] of every agent in the order the phone
 * recorded them (oldest first, nothing dropped while the history setting keeps all), the [agents] for the filter
 * (the home lane first once known, then the last `welcome.lanes` order, then lanes seen only in the store, which are
 * read-only), the [homeLane] once an answer named it, [earlierUnreadable] when the stored chat could not be read at
 * start (it was set aside, never overwritten; a new chat is kept), the [settings], and [uploadCap], the last live
 * `welcome`'s `limits.maxUpload` (null: no files; never stored).
 */
internal data class ChatView(
    val messages: List<ChatMessage> = emptyList(),
    val agents: List<ChatAgent> = emptyList(),
    val homeLane: String? = null,
    val earlierUnreadable: Boolean = false,
    val settings: ChatSettings = ChatSettings(),
    val picks: AgentPicks = AgentPicks(),
    val uploadCap: Long? = null,
) {
    /** The All view's count: every shown agent's unread answers. */
    val unreadAll: Int get() = agents.sumOf { it.unread }

    /** The agent picker over the server's last list, or null while the phone has never heard one. */
    val picker: AgentPicker? get() = picks.takeIf { it.listed.isNotEmpty() }?.let { AgentPicker(it, homeLane) }

    /**
     * The agents of the drum: the switched-on ones of the server's list (home first), all of [agents] while no list is
     * known. A lane the list no longer holds is not in it; its messages stay stored.
     */
    val drum: List<ChatAgent>
        get() = picker?.let { picker -> agents.filter { picker.lists(it.lane) && picker.shows(it.lane) } } ?: agents

    /** Whether the messages of [lane] show: not when the list holds it and its switch is off (they stay stored). */
    fun shows(lane: String?): Boolean = picker?.shows(lane) ?: true

    /** The messages [filter] shows; the home agent's view also holds his questions whose lane is not known yet. */
    fun shown(filter: ChatFilter): List<ChatMessage> {
        val picker = picker
        return messages.filter {
            (picker?.shows(it.lane) != false) &&
                (filter.shows(it.lane) || (it.lane == null && homeLane != null && filter.shows(homeLane)))
        }
    }

    /**
     * [message]'s label: [ChatAuthor.You] only for his own message (set by the phone), else the agent's name: the
     * lane's configured label from the last `welcome` when it sent one, else the answer's own name, else the lane.
     */
    fun author(message: ChatMessage): ChatAuthor =
        if (message.mine) {
            ChatAuthor.You(message.lane ?: homeLane)
        } else {
            ChatAuthor.Agent(labelOf(message.lane) ?: message.agent ?: message.lane.orEmpty())
        }

    /** The configured label of [lane] (`welcome.agents[].name`), or null when the server sent none for it. */
    private fun labelOf(lane: String?): String? =
        agents.firstOrNull { it.lane == lane }?.takeIf { it.displayName != it.name }?.displayName

    override fun toString(): String = "ChatView(messages=${messages.size}, agents=${agents.size})" // never the text

    companion object {
        /**
         * The view of [book] with the agents of the last [welcome] (while none was heard in this process, the list the
         * store kept); [unreadable] from the start-up read. An answer for a switched-off agent counts as unread for no
         * one (it is stored and shows when its switch is on).
         */
        fun of(
            book: ChatBook,
            welcome: LinkAgents,
            unreadable: Boolean,
        ): ChatView {
            val heard = welcome.takeIf { it.lanes.isNotEmpty() } ?: book.picks.asLinkAgents()
            val picker = book.picks.takeIf { it.listed.isNotEmpty() }?.let { AgentPicker(it, book.homeLane) }
            val stored = book.messages.mapNotNull { it.lane } + book.unread.keys
            val lanes = (listOfNotNull(book.homeLane) + heard.lanes + stored).distinct()
            val agents =
                lanes.map { lane ->
                    val name = ChatNames.label(heard.names[lane] ?: book.names[lane], emptyMap(), lane)
                    val label = heard.labels[lane] ?: name
                    val unread = book.unread[lane]?.takeIf { picker?.shows(lane) != false } ?: 0
                    ChatAgent(lane, name, lane in heard.lanes, unread, label, heard.about(lane))
                }
            return ChatView(
                book.messages,
                agents,
                book.homeLane,
                unreadable,
                book.settings,
                book.picks,
                welcome.maxUpload,
            )
        }
    }
}
