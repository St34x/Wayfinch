// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.ErrorBody
import app.hudcompanion.protocol.generated.ReplyChannelBody
import app.hudcompanion.protocol.generated.ReplyChannelChannelsItem
import app.hudcompanion.protocol.generated.ReplyChannelSetBody
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Where agent answers go, as the server last said it (protocol level 3, `reply.channel`): [current] is `glasses` (the
 * app) or one of [channels]' platforms, in the server's order; null before the first `reply.channel` of this app run.
 * [live] is true only while the connection that sent it is up: with no link, or a server that never sends
 * `reply.channel`, it is false and the last values of this app run stay (nothing of it is ever stored on the phone).
 */
public data class ReplyChannels(
    public val current: String? = null,
    public val channels: List<ReplyChannelChannelsItem> = emptyList(),
    public val live: Boolean = false,
)

/** The answer to one [ReplyChannelLane.set]. */
public sealed interface ReplyChannelAnswer {
    /** The server's `reply.channel` names the asked platform as [ReplyChannels.current]. */
    public data object Applied : ReplyChannelAnswer

    /**
     * Not applied: [reason] is the server's `reply_channel_unavailable` (its `error` names the set's id in `corr`), the
     * lane's own `not_offered` (neither `glasses` nor a platform of the last `channels`: nothing is sent) or `offline`
     * (no live `reply.channel`, the set did not go out, or the connection ended while it waited).
     */
    public data class Refused(
        public val reason: String,
    ) : ReplyChannelAnswer
}

/**
 * The reply-channel lane of the link: [state] follows each `reply.channel` of the live connection that passes the
 * state rule (no platform twice, `current` is `glasses` or one of `channels`; the codec checks the rest), anything else
 * leaves it unchanged. [set] sends one `reply.channel.set` {platform} with a new envelope id; THE `error`
 * `reply_channel_unavailable` whose `corr` is that id refuses it, any other is dropped. One set waits at a time: a
 * newer one takes the older one's place (the older gets no answer). Nothing is queued or re-sent. The state lives in
 * memory only; a revocation empties it. It writes no log line (the phone's log lines are a reviewed pin list).
 */
public class ReplyChannelLane internal constructor(
    private val ids: () -> String,
    private val send: (ReplyChannelSetBody, String) -> Boolean,
) {
    private class Waiting(
        val corr: String,
        val platform: String,
        val answer: (ReplyChannelAnswer) -> Unit,
    )

    private val lock = Any()
    private val shown = MutableStateFlow(ReplyChannels())
    private var waiting: Waiting? = null

    /** The last `reply.channel` of this app run and whether its connection is up ([ReplyChannels]). */
    public val state: StateFlow<ReplyChannels> = shown

    /**
     * Asks the server to send agent answers to [platform] (`glasses` = the app); [answer] runs at most once, on the
     * link's thread or at once on the caller's (`not_offered`, `offline`). The [state] changes only when the server's
     * `reply.channel` says so. Never blocks on the network.
     */
    public fun set(
        platform: String,
        answer: (ReplyChannelAnswer) -> Unit = {},
    ) {
        val now = shown.value
        val refusal =
            when {
                !now.live -> OFFLINE
                platform != APP && now.channels.none { it.platform == platform } -> NOT_OFFERED
                else -> null
            }
        if (refusal != null) return answer(ReplyChannelAnswer.Refused(refusal))
        val mine = Waiting(ids(), platform, answer)
        synchronized(lock) { waiting = mine }
        val sent = runCatching { send(ReplyChannelSetBody(platform), mine.corr) }.getOrDefault(false)
        if (!sent && take(mine.corr) != null) answer(ReplyChannelAnswer.Refused(OFFLINE))
    }

    /** A `reply.channel` or an `error` `reply_channel_unavailable` of the live connection. */
    internal fun answer(frame: Envelope) {
        when (val body = frame.body) {
            is ReplyChannelBody -> received(body)
            is ErrorBody -> refused(frame.corr)
            else -> Unit
        }
    }

    /** The live connection ended: [state] is no longer live, a waiting set answers `offline`, never re-sent. */
    internal fun ended() {
        shown.update { it.copy(live = false) }
        val wait = synchronized(lock) { waiting.also { waiting = null } }
        wait?.answer?.invoke(ReplyChannelAnswer.Refused(OFFLINE))
    }

    /** A revocation: as [ended], and the last values are gone. */
    internal fun revoked() {
        ended()
        shown.value = ReplyChannels()
    }

    private fun received(body: ReplyChannelBody) {
        val platforms = body.channels.map { it.platform }
        val fits = platforms.toSet().size == platforms.size && (body.current == APP || body.current in platforms)
        if (!fits) return // the state rule: the frame changes nothing
        shown.value = ReplyChannels(body.current, body.channels, live = true)
        val wait = synchronized(lock) { waiting?.takeIf { it.platform == body.current }?.also { waiting = null } }
        wait?.answer?.invoke(ReplyChannelAnswer.Applied)
    }

    /** THE waiting set's refusal when [corr] names it; any other is dropped. */
    private fun refused(corr: String?) {
        corr?.let(::take)?.answer?.invoke(ReplyChannelAnswer.Refused(UNAVAILABLE))
    }

    private fun take(corr: String): Waiting? =
        synchronized(lock) { waiting?.takeIf { it.corr == corr }?.also { waiting = null } }

    private companion object {
        /** The channel id of the app itself: always offered, the server's default. */
        const val APP = "glasses"
        const val OFFLINE = "offline"
        const val NOT_OFFERED = "not_offered"
        const val UNAVAILABLE = "reply_channel_unavailable"
    }
}
