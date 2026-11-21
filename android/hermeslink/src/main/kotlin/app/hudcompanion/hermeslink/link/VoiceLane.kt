// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.MsgInBody
import app.hudcompanion.protocol.generated.MsgInOrigin
import app.hudcompanion.protocol.generated.MsgInStt
import app.hudcompanion.protocol.generated.VoiceSessionBody
import app.hudcompanion.protocol.generated.VoiceSessionOrigin
import app.hudcompanion.protocol.generated.VoiceTokenBody
import app.hudcompanion.protocol.generated.VoiceTokenGrant
import app.hudcompanion.protocol.generated.VoiceTokenGrantConfig
import app.hudcompanion.protocol.generated.VoiceTokenRefusedReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration

/** What one [VoiceLane.requestGrant] gave; no case prints a token. */
public sealed interface VoiceGrantResult {
    /** The `voice.token` grant of this request; take its token once with [VoiceGrant.takeToken]. */
    public data class Granted(
        public val grant: VoiceGrant,
    ) : VoiceGrantResult

    /** The server's `refused{reason}` (`not_configured`, `cap_reached`, ...). */
    public data class Refused(
        public val reason: VoiceTokenRefusedReason,
    ) : VoiceGrantResult

    /** No matching `voice.token` within [VOICE_GRANT_TIMEOUT]; a later one is dropped. */
    public data object Timeout : VoiceGrantResult

    /** No welcomed connection, or it ended while the request waited: nothing is queued or sent later. */
    public data object Offline : VoiceGrantResult

    /** The device is revoked (`4403`, a marked `403` or a revocation run): nothing is sent. */
    public data object Revoked : VoiceGrantResult
}

/**
 * A `voice.token` grant in RAM only (protocol/README.md "Voice path": the token is a secret). The token is handed out
 * once by [takeToken] and the reference dropped, or dropped by [wipe] (the lane wipes it on revocation and when a
 * later grant arrives). Not a data class: no `equals`, `copy` or `toString` sees the token.
 */
public class VoiceGrant internal constructor(
    public val sessionId: String,
    grant: VoiceTokenGrant,
) {
    public val provider: String = grant.provider
    public val endpoint: String = grant.endpoint
    public val expiresAt: String = grant.expiresAt
    public val sessionCapS: Long = grant.sessionCapS
    public val config: VoiceTokenGrantConfig = grant.config
    private var secret: String? = grant.token

    /** The token on the first call, then null (also after [wipe]). */
    @Synchronized
    public fun takeToken(): String? = secret.also { secret = null }

    /** Drops the token reference; [takeToken] gives null from now on. */
    @Synchronized
    public fun wipe() {
        secret = null
    }

    override fun toString(): String = "VoiceGrant(sessionId=$sessionId, sessionCapS=$sessionCapS)"
}

/** The default of `voice.key_wait_ms` (T1.460; was a hard-coded 1.5 s); above [VOICE_GRANT_TIMEOUT]: init order. */
private val GRANT_TIMEOUT_MS: Long = SettingKeys.VOICE_KEY_WAIT_MS.default.toLong()

/**
 * How long [VoiceLane.requestGrant] waits for its `voice.token` when the caller names no wait: the default of the
 * setting `voice.key_wait_ms` (10 s: above a cold mint on the server, below the 19.5 s the glasses keep the window).
 */
public val VOICE_GRANT_TIMEOUT: Duration = Duration.ofMillis(GRANT_TIMEOUT_MS)

/**
 * The lane's seams on the session: new ULIDs, the `voice.session` send (true only when a welcomed connection took it)
 * and the `msg.in` send (its id, or null).
 */
internal class VoicePorts(
    val ids: () -> String,
    val sendVoice: (VoiceSessionBody, String) -> Boolean,
    val sendIn: (MsgInBody) -> String?,
)

/**
 * The voice lane of the link (T1.445; protocol/README.md "Voice path"). [requestGrant] sends one `voice.session` with
 * a new ULID `sessionId` on the live connection and waits (its `wait`, default [timeout]) for THE `voice.token` whose
 * `sessionId` and `corr` (the request's envelope id) both match; any other `voice.token` is dropped. One request at a
 * time: a second call waits for the first. The end of the connection the request waits on gives
 * [VoiceGrantResult.Offline] (a revocation [VoiceGrantResult.Revoked]); the request is never re-sent. Logs carry fixed
 * words and the refusal's enum name only; each line goes to the link's log and to the [mirror] sink, if one is set.
 */
public class VoiceLane internal constructor(
    private val ports: VoicePorts,
    linkLog: SessionLog,
    private val timeout: Duration = VOICE_GRANT_TIMEOUT,
) {
    private val lock = Any()
    private val turn = Mutex()
    private var waiting: Waiting? = null
    private var issued: VoiceGrant? = null
    private var revoked = false

    @Volatile
    private var mirrored: SessionLog? = null

    /** Each lane line to the link's log, then to the [mirror] sink; a throwing sink loses its copy only. */
    private val log =
        SessionLog { text ->
            linkLog.line(text)
            mirrored?.let { sink -> runCatching { sink.line(text) } }
        }

    private class Waiting(
        val sessionId: String,
        val corr: String,
    ) {
        val answer = CompletableDeferred<VoiceGrantResult>()
        var result: VoiceGrantResult? = null // under the lane's lock
    }

    /**
     * Sends every later line of this lane also to [sink] (null: none), e.g. into the glasses log the log export
     * carries; the link's own log keeps every line. A sink that throws loses that line only.
     */
    public fun mirror(sink: SessionLog?) {
        mirrored = sink
    }

    /**
     * One `voice.session` ([origin], [followUp] sent only when true) and its answer within [wait] (the setting
     * `voice.key_wait_ms`; the audio of the turn is kept in RAM meanwhile); see the class KDoc.
     */
    @Suppress("RedundantSuspendModifier") // reason: detekt types against kotlin-stdlib only (KB), withLock suspends
    public suspend fun requestGrant(
        origin: VoiceSessionOrigin,
        followUp: Boolean = false,
        wait: Duration = timeout,
    ): VoiceGrantResult =
        turn.withLock {
            val pending = Waiting(ports.ids(), ports.ids())
            val open = synchronized(lock) { (!revoked).also { if (it) waiting = pending } }
            if (!open) return@withLock VoiceGrantResult.Revoked
            val body = VoiceSessionBody(pending.sessionId, origin, followUp.takeIf { it })
            var kept: VoiceGrantResult? = null
            try {
                val sent = runCatching { ports.sendVoice(body, pending.corr) }.getOrDefault(false)
                val result =
                    when {
                        !sent -> VoiceGrantResult.Offline
                        else -> withTimeoutOrNull(wait.toMillis()) { pending.answer.await() } ?: timedOut()
                    }
                result.also { kept = it }
            } finally {
                retire(pending, kept)
            }
        }

    /** A spoken `msg.in` ([HermesLink.sendSpoken]): its id, or null without a welcomed connection or once revoked. */
    internal fun sendSpoken(
        text: String,
        origin: VoiceSessionOrigin,
        stt: MsgInStt,
    ): String? = if (synchronized(lock) { revoked }) null else ports.sendIn(spokenBody(text, origin, stt))

    private fun timedOut(): VoiceGrantResult = VoiceGrantResult.Timeout.also { log.line("link: voice timeout") }

    /** Ends [wait]: no later `voice.token` matches it, and a grant it got but did not return ([kept]) is wiped. */
    private fun retire(
        wait: Waiting,
        kept: VoiceGrantResult?,
    ) {
        val late = synchronized(lock) { wait.result.also { if (waiting === wait) waiting = null } }
        if (late !== kept) (late as? VoiceGrantResult.Granted)?.grant?.wipe()
    }

    /** A `voice.token` of the live connection: the waiting request's answer when `sessionId` and `corr` match. */
    internal fun answer(frame: Envelope) {
        val body = frame.body as? VoiceTokenBody ?: return
        val result = resultOf(body)
        val wait = synchronized(lock) { matched(frame.corr, body.sessionId, result) }
        if (wait == null || result == null) {
            (result as? VoiceGrantResult.Granted)?.grant?.wipe()
            log.line("link: voice dropped")
        } else {
            wait.answer.complete(result)
            log.line(outcomeLine(result))
        }
    }

    /** Under [lock]: the waiting request [result] answers (same `corr` and `sessionId`), now answered; else null. */
    private fun matched(
        corr: String?,
        sessionId: String,
        result: VoiceGrantResult?,
    ): Waiting? {
        val wait = waiting?.takeIf { result != null && it.corr == corr && it.sessionId == sessionId } ?: return null
        waiting = null
        wait.result = result
        if (result is VoiceGrantResult.Granted) {
            issued?.wipe() // a grant is used at once and once: the one before it is spent
            issued = result.grant
        }
        return wait
    }

    /** The connection ended ([revoked]: by a revocation): the waiting request ends; after a revocation, for good. */
    internal fun ended(revoked: Boolean) {
        val outcome: VoiceGrantResult
        val wait =
            synchronized(lock) {
                if (revoked) {
                    this.revoked = true
                    issued?.wipe()
                    issued = null
                }
                outcome = if (this.revoked) VoiceGrantResult.Revoked else VoiceGrantResult.Offline
                waiting?.also {
                    it.result = outcome
                    waiting = null
                }
            }
        wait?.answer?.complete(outcome)
    }

    private fun resultOf(body: VoiceTokenBody): VoiceGrantResult? {
        val grant = body.grant
        val refused = body.refused
        return when {
            grant != null -> VoiceGrantResult.Granted(VoiceGrant(body.sessionId, grant))
            refused != null -> VoiceGrantResult.Refused(refused.reason)
            else -> null
        }
    }

    private fun outcomeLine(result: VoiceGrantResult): String =
        when (result) {
            is VoiceGrantResult.Refused -> "link: voice refused ${result.reason.name.lowercase()}"
            else -> "link: voice granted"
        }
}

/**
 * Sends spoken [text] as `msg.in` with [origin] (`ptt` or `wake`, never `typed`) and the [stt] block (T1.445): its id,
 * or null unless a `welcome` is current and the device is not revoked. Never queued: link down = null, nothing later.
 */
public fun HermesLink.sendSpoken(
    text: String,
    origin: VoiceSessionOrigin,
    stt: MsgInStt,
): String? = voice.sendSpoken(text, origin, stt)

private fun spokenBody(
    text: String,
    origin: VoiceSessionOrigin,
    stt: MsgInStt,
): MsgInBody {
    val inOrigin =
        when (origin) {
            VoiceSessionOrigin.PTT -> MsgInOrigin.PTT
            VoiceSessionOrigin.WAKE -> MsgInOrigin.WAKE
        }
    return MsgInBody(text, inOrigin, stt = stt)
}
