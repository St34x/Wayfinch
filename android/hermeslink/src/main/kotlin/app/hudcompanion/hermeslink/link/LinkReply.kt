// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.WelcomeBody

/**
 * One `msg.out` with its envelope's `corr` (T1.455): the id of the `msg.in` it answers, or null when the server sent
 * none (an answer to another device's message, a notice). The phone matches a spoken turn's answer by it (B-61).
 * [id] and [ts] are the envelope's own id and time (null only where a test or an old caller builds one without): a
 * frame the server replays after a reconnect carries the same [id], so the chat lists it once. [lane] is the lane of
 * the body's `chatId` (`glasses:<lane>`), the server-written address the chat files the answer under.
 */
public class LinkReply(
    public val corr: String?,
    public val body: MsgOutBody,
    public val id: String? = null,
    public val ts: String? = null,
) {
    public val lane: String get() = body.chatId.removePrefix(CHAT_PREFIX)

    override fun toString(): String = "LinkReply(corr=$corr, final=${body.final})" // never the text

    private companion object {
        const val CHAT_PREFIX = "glasses:"
    }
}

/**
 * The agents of the last `welcome` (protocol level 2): [lanes] in the server's order (the lanes this phone may write
 * to) and [names], lane -> the Hermes profile it is routed to (`welcome.agents`; empty from an older server). Empty
 * before the first `welcome` and after a revocation; kept while the link is down, so a screen can still name them.
 * [labels] and [descriptions] are lane -> the item's optional `name` and `about`, written by the server's operator
 * (never by an agent), with every control and bidi override character removed and cut to 64 / 120 characters; a lane
 * without one has no entry. [displayName] and [about] read them per lane. [maxUpload] is the last `welcome`'s
 * `limits.maxUpload` (bytes; 0 = no cap of the server's; null = the server takes no files).
 */
public data class LinkAgents(
    public val lanes: List<String> = emptyList(),
    public val names: Map<String, String> = emptyMap(),
    public val labels: Map<String, String> = emptyMap(),
    public val descriptions: Map<String, String> = emptyMap(),
    public val maxUpload: Long? = null,
) {
    /** The label to show for [lane]: its `name`, else its profile, else the lane itself. */
    public fun displayName(lane: String): String = labels[lane] ?: names[lane] ?: lane

    /** What [lane]'s agent does (its `about`), or null when the server sent none. */
    public fun about(lane: String): String? = descriptions[lane]
}

/** Control (C0, DEL, C1), line and paragraph separator and bidi override characters: never part of a label. */
private val NOT_IN_A_LABEL = Regex("[\\u0000-\\u001f\\u007f-\\u009f\\u2028\\u2029\\u202a-\\u202e\\u2066-\\u2069]")
private const val NAME_MAX_CHARS = 64
private const val ABOUT_MAX_CHARS = 120

/** [text] without the characters a label never holds, cut to [max] code points; null when nothing is left. */
private fun labelText(
    text: String?,
    max: Int,
): String? {
    val kept = text?.replace(NOT_IN_A_LABEL, "") ?: return null
    val end = if (kept.codePointCount(0, kept.length) > max) kept.offsetByCodePoints(0, max) else kept.length
    return kept.substring(0, end).ifEmpty { null }
}

/** The [LinkAgents] of [welcome]: its lanes, and the profile, label and description of each `welcome.agents` item. */
internal fun agentsOf(welcome: WelcomeBody): LinkAgents {
    val items = welcome.agents.orEmpty()
    return LinkAgents(
        lanes = welcome.lanes,
        names = items.associate { it.lane to it.profile },
        labels = items.mapNotNull { item -> labelText(item.name, NAME_MAX_CHARS)?.let { item.lane to it } }.toMap(),
        descriptions =
            items.mapNotNull { item -> labelText(item.about, ABOUT_MAX_CHARS)?.let { item.lane to it } }.toMap(),
        maxUpload = welcome.limits.maxUpload,
    )
}
