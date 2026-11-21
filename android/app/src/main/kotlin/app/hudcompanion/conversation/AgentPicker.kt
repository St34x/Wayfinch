// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkAgents

/**
 * One agent of the server's list as the phone keeps it between connects (`welcome.agents`): its [lane], the [profile]
 * it is routed to, and the optional operator-written [label] (`name`) and [about]. Server-written fields only.
 */
internal data class ListedAgent(
    val lane: String,
    val profile: String,
    val label: String? = null,
    val about: String? = null,
) {
    /** What a row, a chip and a label show: the configured label, else the profile. */
    val title: String get() = label ?: profile
}

/**
 * What the agent picker keeps in the chat store, as pure values: the last [listed] agents of the server (so the picker
 * opens offline), the lanes the phone switched [on] (never a lane the server no longer lists) and the lanes the
 * operator has [seen] in the open picker (the `New` mark clears for them). Nothing here is sent anywhere: a switch is a
 * filter inside what the server offers, never a grant.
 */
internal data class AgentPicks(
    val listed: List<ListedAgent> = emptyList(),
    val on: Set<String> = emptySet(),
    val seen: Set<String> = emptySet(),
) {
    /** The picks after a `welcome` carrying [agents]; an empty list changes nothing (no answer is not "none"). */
    fun welcomed(agents: LinkAgents): AgentPicks {
        if (agents.lanes.isEmpty()) return this
        val list = agents.lanes.distinct().map { listedOf(agents, it) }
        val lanes = list.map { it.lane }.toSet()
        // the first list ever is not news: nothing in it is New; later, a lane the phone never saw is
        val known = if (listed.isEmpty()) lanes else seen.intersect(lanes)
        return AgentPicks(list, on.intersect(lanes), known)
    }

    /** The picks with every listed agent seen (the picker was opened and closed once with them listed). */
    fun seenAll(): AgentPicks = copy(seen = listed.map { it.lane }.toSet())

    /** The list as a [LinkAgents], for a phone that has not heard a `welcome` yet. */
    fun asLinkAgents(): LinkAgents =
        LinkAgents(
            lanes = listed.map { it.lane },
            names = listed.associate { it.lane to it.profile },
            labels = listed.mapNotNull { agent -> agent.label?.let { agent.lane to it } }.toMap(),
            descriptions = listed.mapNotNull { agent -> agent.about?.let { agent.lane to it } }.toMap(),
        )

    private fun listedOf(
        agents: LinkAgents,
        lane: String,
    ) = ListedAgent(lane, agents.names[lane] ?: lane, agents.labels[lane], agents.about(lane))
}

/** Why a row's switch cannot move. */
internal enum class PickerLock { NONE, HOME, LAST_ON }

/** One row of the picker: [title] (`name`, else the profile), [about], the switch [on], its [lock], and [isNew]. */
internal data class PickerRow(
    val lane: String,
    val title: String,
    val about: String?,
    val on: Boolean,
    val lock: PickerLock,
    val isNew: Boolean,
)

/**
 * The agent picker as a pure model over [picks] and the [homeLane] an answer named (null: not known yet, so the first
 * listed agent is the home agent). The home agent is always on and locked; at least one agent stays on (the last
 * on-switch is locked); a new agent is off; the rows are the home agent first, then the server's order.
 */
internal class AgentPicker(
    private val picks: AgentPicks,
    homeLane: String?,
) {
    private val lanes = picks.listed.map { it.lane }

    /** The home agent's lane when the list holds it (the first agent while the home lane is not known), else null. */
    val home: String? =
        when {
            homeLane != null -> homeLane.takeIf { it in lanes }
            else -> lanes.firstOrNull()
        }

    /** The lanes switched on: the stored ones that are still listed, plus the home agent; never none while listed. */
    val on: Set<String> =
        (picks.on.intersect(lanes.toSet()) + listOfNotNull(home))
            .ifEmpty { setOfNotNull(lanes.firstOrNull()) }

    val rows: List<PickerRow> =
        picks.listed
            .sortedBy { if (it.lane == home) 0 else 1 } // stable: the server's order after the home agent
            .map { PickerRow(it.lane, it.title, it.about, it.lane in on, lockOf(it.lane), it.lane !in picks.seen) }

    /** How many agents are on and how many are listed: the button's name `Agents, <n> of <m> on`. */
    val count: Pair<Int, Int> get() = on.size to lanes.size

    /** Whether [lane] is on; a lane the list does not hold is not the picker's to hide (it is not here). */
    fun shows(lane: String?): Boolean = lane == null || lane !in lanes || lane in on

    /** Whether [lane] is one of the listed agents. */
    fun lists(lane: String): Boolean = lane in lanes

    /** The picks after the switch of [lane] moved to [value]; a locked or unlisted switch changes nothing. */
    fun switched(
        lane: String,
        value: Boolean,
    ): AgentPicks {
        val next =
            when {
                lane !in lanes || (!value && lockOf(lane) != PickerLock.NONE) -> on
                value -> on + lane
                else -> on - lane
            }
        return picks.copy(on = next)
    }

    private fun lockOf(lane: String): PickerLock =
        when {
            lane == home -> PickerLock.HOME
            on.size == 1 && lane in on -> PickerLock.LAST_ON
            else -> PickerLock.NONE
        }
}

/** The server's agents from a `welcome` (see [AgentPicks.welcomed]); the switches keep what is still listed. */
internal fun ChatBook.listed(agents: LinkAgents): ChatBook = copy(picks = picks.welcomed(agents))

/** The switch of [lane] moved to [on] in the agent picker (its rules: [AgentPicker.switched]). */
internal fun ChatBook.switched(
    lane: String,
    on: Boolean,
): ChatBook = copy(picks = AgentPicker(picks, homeLane).switched(lane, on))

/** The agent picker was opened and closed with these agents listed: nothing in it is New any more. */
internal fun ChatBook.pickerSeen(): ChatBook = copy(picks = picks.seenAll())
