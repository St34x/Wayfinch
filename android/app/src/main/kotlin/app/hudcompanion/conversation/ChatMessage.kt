// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

/** Where a question came from: typed in the chat, or spoken through "Hey Even" (`msg.in` origin `wake`). */
internal enum class ChatOrigin { TYPED, VOICE }

/**
 * A message's state: his question [SENT] or [NOT_SENT] (with a [NotSentReason]); an answer [RECEIVING] while its
 * parts arrive, [COMPLETE] once its `final` part is in.
 */
internal enum class ChatState { SENT, NOT_SENT, RECEIVING, COMPLETE, UPLOADING }

/**
 * Why a question did not go: the phone refused the lane before any frame, or the server refused it by code; or one of
 * its files did not upload, one value per reason word of the attachments UX (section 2, step 10). New values go last:
 * the stored book keeps the ordinals.
 */
internal enum class NotSentReason {
    LANE_NOT_ENROLLED,
    LANE_FORBIDDEN,
    LANE_UNROUTED,
    NO_CONNECTION,
    FILE_TOO_LARGE,
    SERVER_FULL,
    UPLOAD_FAILED,
    FILE_GONE,
}

/**
 * One file of a message: his, as the picker named it ([size] null: not known), or an agent's from `msg.out.file`
 * ([fileId], [kind] and [expiresAt] (epoch ms) as the server wrote them; [expired] once a download answered `410`).
 * The card shows these, never bytes; the name is display text only, never part of a path.
 */
internal data class ChatFile(
    val name: String,
    val size: Long?,
    val mime: String?,
    val fileId: String? = null,
    val kind: String? = null,
    val expiresAt: Long? = null,
    val expired: Boolean = false,
)

/**
 * One chat message. [mine] is his own message: set only by the phone's own send ([ChatLog.asked]), never from
 * anything the server or an agent wrote, and kept inside the sealed record. [lane] files it under an agent; a
 * question to the home agent has none until its answer names the lane. [agent] is an answer's name label: the
 * server-written `msg.out.agent` when it is a profile name, else the `welcome.agents` profile of the lane, else the
 * lane. [time] is epoch milliseconds (the phone's clock for his messages, the envelope `ts` for answers). [corr] is the
 * question an answer belongs to. [parts] are the envelope ids of an answer's parts: a part the server replays after a
 * reconnect is listed once. [files] are his message's files (state [ChatState.UPLOADING] until the last `201`, then
 * the `msg.in` leaves). The text is untrusted plain text: never parsed, never logged.
 */
internal data class ChatMessage(
    val id: String,
    val time: Long,
    val mine: Boolean,
    val lane: String?,
    val agent: String?,
    val origin: ChatOrigin,
    val text: String,
    val corr: String?,
    val state: ChatState,
    val notSent: NotSentReason? = null,
    val parts: List<String> = emptyList(),
    val files: List<ChatFile> = emptyList(),
) {
    override fun toString(): String = "ChatMessage(id=$id, mine=$mine, lane=$lane, state=$state)" // never the text
}

/** The view the chat shows: every agent mixed ([All]) or one agent's conversation ([Agent], by lane). */
internal sealed interface ChatFilter {
    fun shows(lane: String?): Boolean

    data object All : ChatFilter {
        override fun shows(lane: String?): Boolean = true
    }

    data class Agent(
        val lane: String,
    ) : ChatFilter {
        override fun shows(lane: String?): Boolean = lane == this.lane
    }
}

/** Who a message is from, for its label line: his own ([You], to [You.to]) or an agent's ([Agent], by name). */
internal sealed interface ChatAuthor {
    data class You(
        val to: String?,
    ) : ChatAuthor

    data class Agent(
        val name: String,
    ) : ChatAuthor
}

/**
 * One agent of the chat: a lane of this phone with its profile [name] (or the lane); [writable] while the lane is in
 * the last `welcome.lanes` (a lane seen only in the store is read-only); [unread] answers that arrived while it was not
 * shown. [displayName] is what a label, chip or picker row shows: the server's configured `name` of the lane when the
 * last `welcome` sent one, else [name]; [about] is the lane's `about`, or null.
 */
internal data class ChatAgent(
    val lane: String,
    val name: String,
    val writable: Boolean,
    val unread: Int,
    val displayName: String = name,
    val about: String? = null,
)

/** The history setting: keep all (the default), or only the last [LastDays.days] days or [LastMessages.count]. */
internal sealed interface HistoryRule {
    data object KeepAll : HistoryRule

    data class LastDays(
        val days: Int,
    ) : HistoryRule

    data class LastMessages(
        val count: Int,
    ) : HistoryRule
}

/** Who a new message goes to: the server's home agent (the default), or the agent picked last. */
internal enum class Addressee { HOME, LAST_PICKED }

/**
 * The chat's settings, kept in the sealed store: [history] (default keep all, nothing is ever removed), who a message
 * typed in the All view goes to ([allWritesTo], default the home agent) and who a spoken question goes to ([voiceTo],
 * default the home agent).
 */
internal data class ChatSettings(
    val history: HistoryRule = HistoryRule.KeepAll,
    val allWritesTo: Addressee = Addressee.HOME,
    val voiceTo: Addressee = Addressee.HOME,
)
