// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

/**
 * One `msg.out` part as the chat takes it: the envelope [id] (null only from a caller without one), the `corr` of the
 * question it answers, the [lane] of its `chatId`, the [agent] name label already resolved ([ChatNames.label]), the
 * part's [text], whether it is the [final] part, its envelope time and the agent's [file] (`msg.out.file`), if any.
 */
@Suppress("LongParameterList") // reason: one msg.out part as the wire carries it, plus the resolved label and time
internal class ChatPart(
    val id: String?,
    val corr: String?,
    val lane: String,
    val agent: String,
    val text: String,
    val final: Boolean,
    val time: Long,
    val file: ChatFile? = null,
) {
    override fun toString(): String = "ChatPart(id=$id, lane=$lane, final=$final)" // never the text
}

/**
 * What the chat keeps on disk, as pure values: every message in the order the phone recorded it, the unread count per
 * lane, the last agent name seen per lane, the home lane once an answer to a home-lane question named it, and the
 * settings. Every change is a pure function, so the owner applies it under one lock and stores the result whole.
 * The [picks] are the agent picker's (the server's last list, the switches, the seen set; see [AgentPicks]).
 */
internal data class ChatBook(
    val messages: List<ChatMessage> = emptyList(),
    val unread: Map<String, Int> = emptyMap(),
    val names: Map<String, String> = emptyMap(),
    val homeLane: String? = null,
    val settings: ChatSettings = ChatSettings(),
    val picks: AgentPicks = AgentPicks(),
) {
    /** His own message, as the phone's own send recorded it. */
    fun asked(message: ChatMessage): ChatBook = copy(messages = messages + message.copy(mine = true))

    /**
     * One answer part: a part whose envelope id is already listed (a replay after a reconnect) changes nothing; a
     * part joins the open (receiving) answer of the same lane and `corr`, else it starts a new answer card, which
     * counts as unread for its lane unless [shown] says that lane is on screen. A `final` part completes the card.
     */
    fun replied(
        part: ChatPart,
        shown: (String) -> Boolean,
    ): ChatBook {
        if (part.id != null && messages.any { part.id in it.parts }) return this
        val open = messages.indexOfLast { it.isOpenAnswer(part) }
        val next = if (open >= 0) joined(open, part) else started(part, shown(part.lane))
        return next.copy(names = names + (part.lane to part.agent)).filed(part)
    }

    /** The server refused his question [id] (`lane_forbidden`, `lane_unrouted`): it is marked not sent. */
    fun refused(
        id: String,
        reason: NotSentReason,
    ): ChatBook =
        copy(
            messages =
                messages.map {
                    if (it.mine && it.id == id) it.copy(state = ChatState.NOT_SENT, notSent = reason) else it
                },
        )

    /** The lanes [filter] shows are on screen: their unread counts clear. */
    fun seen(filter: ChatFilter): ChatBook = copy(unread = unread.filterKeys { !filter.shows(it) })

    /**
     * "Clear chat" from his tap: everything ([lane] null) or one agent's messages (for the home lane also his
     * questions whose lane is not known yet) and that agent's unread count.
     */
    fun cleared(lane: String?): ChatBook {
        if (lane == null) return copy(messages = emptyList(), unread = emptyMap())
        val home = lane == homeLane
        return copy(
            messages = messages.filterNot { it.lane == lane || (home && it.lane == null) },
            unread = unread - lane,
        )
    }

    /** The history setting applied at [now] (epoch ms); the default keeps everything. */
    fun pruned(now: Long): ChatBook =
        when (val rule = settings.history) {
            HistoryRule.KeepAll -> this
            is HistoryRule.LastDays -> copy(messages = messages.filter { it.time >= now - rule.days * DAY_MS })
            is HistoryRule.LastMessages -> copy(messages = messages.takeLast(rule.count.coerceAtLeast(0)))
        }

    private fun ChatMessage.isOpenAnswer(part: ChatPart): Boolean =
        !mine && lane == part.lane && corr == part.corr && state == ChatState.RECEIVING

    private fun joined(
        at: Int,
        part: ChatPart,
    ): ChatBook {
        val old = messages[at]
        val grown =
            old.copy(
                text = old.text + part.text,
                state = if (part.final) ChatState.COMPLETE else ChatState.RECEIVING,
                parts = old.parts + listOfNotNull(part.id),
                files = old.files + listOfNotNull(part.file),
            )
        return copy(messages = messages.toMutableList().also { it[at] = grown })
    }

    private fun started(
        part: ChatPart,
        onScreen: Boolean,
    ): ChatBook {
        val message =
            ChatMessage(
                id = part.id ?: "part-${messages.size}",
                time = part.time,
                mine = false, // set here by the phone for every server frame, whatever the frame says
                lane = part.lane,
                agent = part.agent,
                origin = ChatOrigin.TYPED,
                text = part.text,
                corr = part.corr,
                state = if (part.final) ChatState.COMPLETE else ChatState.RECEIVING,
                parts = listOfNotNull(part.id),
                files = listOfNotNull(part.file),
            )
        val count = if (onScreen) unread else unread + (part.lane to (unread[part.lane] ?: 0) + 1)
        return copy(messages = messages + message, unread = count)
    }

    /** His question to the home lane (no lane yet) that [part] answers is filed under the part's lane. */
    private fun filed(part: ChatPart): ChatBook {
        val asked = messages.indexOfFirst { part.corr != null && it.mine && it.id == part.corr && it.lane == null }
        if (asked < 0) return this
        val filed = messages.toMutableList().also { it[asked] = it[asked].copy(lane = part.lane) }
        return copy(messages = filed, homeLane = part.lane)
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
