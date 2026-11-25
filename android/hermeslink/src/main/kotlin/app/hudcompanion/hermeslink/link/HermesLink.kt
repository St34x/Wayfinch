// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.hermeslink.link.backoff.ReconnectBackoff
import app.hudcompanion.hermeslink.link.revoke.spkiSha256Hex
import app.hudcompanion.hermeslink.link.session.LinkSend
import app.hudcompanion.hermeslink.link.session.LinkSession
import app.hudcompanion.hermeslink.link.session.SeqFloor
import app.hudcompanion.hermeslink.link.session.SessionEvents
import app.hudcompanion.hermeslink.link.session.SessionSetup
import app.hudcompanion.hermeslink.link.session.monotonicClock
import app.hudcompanion.hermeslink.link.state.LinkDecision
import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.LinkNetwork
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.LinkStates
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import app.hudcompanion.hermeslink.link.tls.LinkPlan
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.MsgInAttachmentsItem
import app.hudcompanion.protocol.generated.MsgInBody
import app.hudcompanion.protocol.generated.MsgInOrigin
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.WelcomeBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

/**
 * The one entry PROTO-A uses (T1.24h): composes the planner (T1.24a), the states (T1.24e), the session (T1.24b) and
 * the backoff (T1.24g). One [LinkStates], [ReconnectBackoff] and [SeqFloor] per facade, kept across [stop] and
 * [start]. The clock is one `monotonicClock` for both classes. The link URL comes only from the planner. A revoked
 * flag or a wipe-pending flag that is set re-runs the revocation; one that cannot be read, or a missing canary while a
 * token is stored, means no attempt at all; `NO_IDENTITY` and the other refusals are an error [state] and wipe
 * nothing. `decided` and the step-1 hook never block: a reconnect wait is scheduled through [LinkTiming.waits].
 * [ReconnectBackoff] is single-owner: it is called only under [lock], which is held across no call into [LinkSession].
 * One facade per [app.hudcompanion.hermeslink.link.revoke.RevokeWiring]: each facade registers a step-1 hook. After a
 * revocation it hands on nothing more and `REVOKED` holds for its life (re-enrolment builds a new link). T1.375 (rule
 * L6): while started, outside `REENROL`, `UPDATE_APP` and `REVOKED`, an attempt that makes no socket (a refused plan, a
 * throw, no socket with no hold left and no live connection) arms the next backoff wait itself: the loop never ends.
 */
@Suppress("TooManyFunctions") // reason: send(text, lane) (a chosen agent's lane, AC-3) is the 11th; one action each
public class HermesLink(
    private val parts: LinkParts,
    private val timing: LinkTiming = LinkTiming(),
) {
    private val lock = Any()
    private val clock = monotonicClock(timing.nanos)
    private val states = LinkStates(parts.revoke.sequence, { staleSignal(generation, retired, parts) }, clock)
    private val backoff = ReconnectBackoff(clock, timing.jitter)
    private val inbound = Channel<LinkReply>(MESSAGE_BUFFER)
    private val status = MutableStateFlow(LinkStatus())
    private val scope = CoroutineScope(SupervisorJob() + timing.dispatcher)
    private var running = false
    private var epoch = 0
    private var collector: Job? = null
    private val retry = Retry()

    @Volatile
    private var revoked = false

    /** The SPKI SHA-256 of the identity the last accepted attempt was built from: its generation (B1). */
    @Volatile
    private var generation: String? = null

    /** Set by a committed swap's stop ([stop] with `retire`): every later revocation signal here is stale (QA I-1). */
    @Volatile
    private var retired = false
    private val claimed: Boolean get() = running || retired // REV R-2: a retired link never starts again
    private val setup = SessionSetup(parts.hello, SeqFloor(0), Events(), welcomeTimeout = timing.welcomeTimeout)
    private val session = LinkSession(states, setup, parts.log, timing.sessionIo)

    /** The link's state; an error state has [LinkStatus.isError]. */
    public val state: StateFlow<LinkStatus> = status

    /** T1.455: each `msg.out` with its `corr` (the answered `msg.in` id, B-61); collect it or [messages], not both. */
    public val replies: Flow<LinkReply> = inbound.receiveAsFlow().filter { !revoked }

    /**
     * The `msg.out` frames in `seq` order, for ONE long-lived collector (the link's service), never a lifecycle-bound
     * UI collector: a channel, not a `SharedFlow`; a second collector splits the frames, one cancelled mid-hand-off
     * loses that frame. A frame waits until collected; a full buffer suspends the drain, the session inbox fills and
     * ends the connection `BACKLOG_FULL` (server replays). After revocation step 1 nothing comes out (SEC N-5, N-10).
     */
    public val messages: Flow<MsgOutBody> = replies.map { it.body }

    private val lanes = Channel<LaneRefusal>(MESSAGE_BUFFER)
    private val known = MutableStateFlow(LinkAgents())

    /**
     * The server's lane refusals of sent `msg.in`s (id and code), for one collector. A refusal that finds the buffer
     * full is dropped and logged by its code only; it acks nothing. Nothing comes out after a revocation.
     */
    public val refusals: Flow<LaneRefusal> = lanes.receiveAsFlow().filter { !revoked }

    /** The lanes and agent names of the last `welcome` ([LinkAgents]); empty before it and after a revocation. */
    public val agents: StateFlow<LinkAgents> = known

    /** T1.445: `voice.session` -> `voice.token` on the live connection ([VoiceLane]); the grant lives in RAM only. */
    public val voice: VoiceLane =
        VoiceLane(VoicePorts(session.frames::newId, session::sendVoice, session::send), parts.log)

    /** WEATHER-PHONE: `weather.request` -> `weather.current` / `weather.unavailable` on the live connection. */
    public val weather: WeatherLane = WeatherLane(session.frames::newId, session::sendWeather, parts.log)

    /** Protocol level 3: the server's `reply.channel` (memory only) and `reply.channel.set` on the live connection. */
    public val replyChannel: ReplyChannelLane = ReplyChannelLane(session.frames::newId, session::sendReplyChannel)

    init {
        parts.revoke.sequence.register(RevocationStep.STOP_SENDING) {
            halt()
            revoked = true
            known.value = LinkAgents()
            replyChannel.revoked()
            voice.ended(revoked = true) // a waiting grant request ends `Revoked`, an unused grant is wiped
            weather.ended()
            var dropped = inbound.tryReceive().getOrNull() // SEC N-5: what the inbox holds is not handed on
            while (dropped != null) dropped = inbound.tryReceive().getOrNull()
            scope.launch { session.close() } // never on the caller's thread: this hook runs under the sequence's lock
        }
    }

    /**
     * Starts the link: re-runs the revocation when its flag or the wipe-pending flag is set, makes no attempt when one
     * cannot be read or the canary is missing while a token is stored, and keeps a revocation of this process without
     * an attempt; while its flag write failed, it re-runs it so a recovered disk gets the flag (SEC SF-11). It reads
     * the preferences and the sealed stores and may run the sequence on the caller's thread: call it off the main
     * thread. After a refusal (`REENROL`, an error state) the link stays started; [stop] and [start] read again.
     * A link a committed swap retired ([stop] with `retire`) never starts again: it would run outside its owner (R-2).
     */
    public fun start() {
        val mine =
            synchronized(lock) {
                if (claimed) return
                running = true
                status.update { it.copy(started = true) }
                ++epoch
            }
        val source = parts.source
        val stored = { source.inputs().identity?.leaf } // SEC N-8: step 0 of a re-run records this identity
        val resumed = runCatching { states.resumeAtStart { parts.revoke.resumeAtStart(stored) } }
        val stopped =
            when {
                states.state == LinkState.REVOKED -> revokedStatus(resumed.getOrNull() ?: states.lastRevocation)
                resumed.isFailure -> LinkStatus(fault = LinkFault.FLAG_UNREADABLE)
                else -> null
            }
        if (stopped != null) {
            halt()
            status.value = stopped
            return
        }
        synchronized(lock) {
            if (collector == null) {
                collector =
                    scope.launch {
                        session.incoming.collect { frame ->
                            val body = frame.body as? MsgOutBody
                            if (body != null && !revoked) inbound.send(LinkReply(frame.corr, body, frame.id, frame.ts))
                        }
                    }
            }
        }
        retry.safely(mine)
    }

    /**
     * Stops the link and ends the backoff's up-time chain (the step is kept); the status is no longer started. With
     * [retire] (a committed re-enrolment swap's stop hook, T1.376a QA I-1) every later revocation signal here is stale;
     * one decided right now (under [LinkStates]' lock, held through the whole sequence) finishes first.
     */
    public fun stop(retire: Boolean = false) {
        if (retire) synchronized(states) { retired = true }
        synchronized(lock) {
            halt()
            backoff.onStopped()
        }
        session.close()
        synchronized(lock) { if (!running) status.update { it.copy(connected = false, started = false) } }
    }

    /**
     * T1.375 "retry now" (a tap, a network return): drops the pending wait (its attempt finds a newer epoch and does
     * nothing) and makes one automatic attempt now, still honouring a hold (`4409`: no socket, the rest is armed).
     * T1.411: false (nothing read; status, epoch, backoff unchanged) unless started, while a connection is live
     * (opened, welcomed or not), in `REENROL`, `UPDATE_APP`, `REVOKED`, and within [RETRY_NOW_FLOOR] of the last call
     * that made an attempt (a dropped call keeps the pending wait and any hold). True when a socket was opened. It
     * reads the stores: call it off the main thread.
     */
    public fun retryNow(): Boolean {
        val idle = states.state !in NO_AUTOMATIC && !session.isLive() && !revoked // outside [lock]: own locks
        val mine = synchronized(lock) { if (idle && running && retry.pastFloor()) ++epoch else null }
        return mine != null && retry.safely(mine)
    }

    /**
     * The re-enrol state's "Try again": one attempt granted by `LinkStates.tryAgain()` (only in `REENROL`, once per
     * tap, never while the revocation runs); else false, nothing read or built (SEC SF-9). It reads the sealed stores
     * and builds a client on the caller's thread (call it off the main thread); the decision follows the usual rules.
     */
    public fun tryAgain(): Boolean {
        val mine = synchronized(lock) { epoch.takeIf { running } } ?: return false
        return states.tryAgain(spend = false) && retry.safely(mine, tap = true)
    }

    /** Sends [text] as a typed `msg.in`: its id (a [refusals] item names it), or null unless a `welcome` is current. */
    public fun send(text: String): String? = session.send(MsgInBody(text, MsgInOrigin.TYPED))

    /** Sends a typed `msg.in` to [lane] (null: home; refused unless in `welcome.lanes`), [fileIds] as `attachments`. */
    public fun send(
        text: String,
        lane: String?,
        fileIds: List<String> = emptyList(),
    ): LinkSend {
        val files = fileIds.map(::MsgInAttachmentsItem).ifEmpty { null } // level 4; text may be empty with files
        return session.sendTo(MsgInBody(text, MsgInOrigin.TYPED, attachments = files), lane)
    }

    private fun halt() =
        synchronized(lock) {
            running = false
            epoch++
        }

    private fun current(forEpoch: Int): Boolean = synchronized(lock) { running && epoch == forEpoch }

    /** Writes [next] only while [forEpoch] is current: a `stop()` or a revocation in between wins (SEC SF-9). */
    private fun show(
        forEpoch: Int,
        next: LinkStatus,
    ) = synchronized(lock) { if (running && epoch == forEpoch) status.value = next.copy(started = true) }

    /**
     * One attempt: automatic (gated by `mayConnect()` in the session) or, with [tap], the one a granted `tryAgain()`
     * allows. A [stop] while the plan was built closes what it opened (SEC SF-4). Step 0's identity is the one of the
     * plan the session accepted (SEC N-3). A refused automatic attempt follows the retry rule ([Retry.refused]); a
     * refused plan arms the next wait (T1.375). A throw reaches [Retry.safely]. Known gap (REV R2-N1): a stale
     * attempt's `close()` ends the connection live then, which a newer `start()` may have opened.
     */
    private fun attempt(
        forEpoch: Int,
        tap: Boolean = false,
    ): Boolean {
        val inputs = if (current(forEpoch)) parts.source.inputs() else null
        val plan = planned(inputs, forEpoch, tap) ?: return false
        val leaf = inputs?.identity?.leaf
        val previous = generation
        generation = leaf?.let(::spkiSha256Hex) // before the socket: a signal can come back before `accepted` runs
        val accepted = { parts.revoke.remember(leaf) }
        val opened = if (tap) session.openAfterTap(plan, accepted) else session.open(plan, accepted)
        if (!opened) generation = previous
        if (opened && !current(forEpoch)) session.close()
        if (!opened && !tap) retry.refused(forEpoch)
        return opened && current(forEpoch) // REV r3 nit: a tap whose connection a stop() closed is no grant
    }

    private fun planned(
        inputs: LinkInputs?,
        forEpoch: Int,
        tap: Boolean,
    ): LinkPlan.Connect? {
        val plan = inputs?.let { parts.source.planner.plan(it) }
        if (plan == LinkPlan.Reenrol) show(forEpoch, LinkStatus(LinkState.REENROL))
        if (plan is LinkPlan.Refused) {
            show(forEpoch, LinkStatus(refused = plan.reason))
            if (!tap) retry.rearm(forEpoch, Rearm.PLAN)
        }
        return plan as? LinkPlan.Connect
    }

    /** T1.375 (rule L6, matrix E18/E90): every automatic attempt that made no socket leads to a next one or a state. */
    private inner class Retry {
        /** When the last [retryNow] that made an attempt ran: the start of its rate floor, under [lock] (T1.411). */
        private var lastNow: Instant? = null

        /** Under [lock]: false within [RETRY_NOW_FLOOR] of the last attempt of [retryNow]; else the floor restarts. */
        fun pastFloor(): Boolean {
            val now = clock()
            val last = lastNow
            if (last != null && now < last.plus(RETRY_NOW_FLOOR)) return false
            lastNow = now
            return true
        }

        /** [attempt] that never throws: an automatic one that throws arms the next wait; a tap is refused. */
        fun safely(
            forEpoch: Int,
            tap: Boolean = false,
        ): Boolean =
            runCatching { attempt(forEpoch, tap) }.getOrElse {
                if (!tap) rearm(forEpoch, Rearm.THROWN)
                false
            }

        /**
         * The next backoff wait after an automatic attempt that made no socket, while [forEpoch] is current and the
         * state allows automatic attempts. The step goes on as after a refused upgrade (never reset).
         */
        fun rearm(
            forEpoch: Int,
            reason: Rearm,
        ) {
            if (states.state in NO_AUTOMATIC) return
            val wait = synchronized(lock) { if (running && epoch == forEpoch) backoff.onRefused(null) else null }
            if (wait == null) return
            // a log that throws never keeps the wait from being armed (T1.411)
            runCatching {
                parts.log.line("link: rearm ${reason.word}") // one fixed word of the enum, nothing else
            }
            timing.waits.after(wait) { safely(forEpoch) }
        }

        /**
         * REV SF-12: a refused automatic attempt that is still current. Inside a hold: one retry after the rest of the
         * hold and at least [MIN_RETRY], tagged with the epoch. In a state that allows no automatic attempt: no retry,
         * and the status shows that state. With a live connection its own end schedules the next attempt; with none
         * (the hold ended between the check and here, or a revocation's run) the next backoff wait is armed.
         */
        fun refused(forEpoch: Int) {
            val left = states.holdLeft()
            val state = states.state
            val wait = maxOf(left, MIN_RETRY)
            when {
                state == LinkState.REVOKED -> show(forEpoch, revokedStatus(states.lastRevocation))

                state in NO_AUTOMATIC -> show(forEpoch, LinkStatus(state))

                left > Duration.ZERO && current(forEpoch) -> timing.waits.after(wait) { safely(forEpoch) }

                // T1.411: the session's own view of a live connection, not a counter that can drift
                !session.isLive() -> rearm(forEpoch, Rearm.OPEN)
            }
        }
    }

    private inner class Events : SessionEvents {
        override fun decided(
            decision: LinkDecision,
            event: LinkEvent,
        ) {
            voice.ended(decision.revoked) // the connection a grant request waits on is gone: it ends, never re-sent
            weather.ended()
            val fault = faultOf(decision) // reads the states' lock: never under [lock]
            val network = runCatching { parts.source.network() }.getOrDefault(LinkNetwork.VALIDATED) // a label only
            val planned =
                synchronized(lock) {
                    status.update { it.after(decision, event, network).copy(fault = fault, started = running) }
                    if (running) backoff.waitFor(decision, event)?.let { it to epoch } else null
                }
            planned?.let { (wait, mine) -> timing.waits.after(wait) { retry.safely(mine) } }
        }

        override fun welcomed(welcome: WelcomeBody) {
            if (!revoked) known.value = agentsOf(welcome)
            synchronized(lock) {
                backoff.onConnected()
                if (running) status.value = LinkStatus(connected = true, started = true)
            }
        }

        override fun laneRefused(
            id: String,
            code: String,
        ) {
            val dropped = !revoked && lanes.trySend(LaneRefusal(id, code)).isFailure
            if (dropped) parts.log.line("link: refusal dropped $code") // the code only: one of two fixed words
        }

        override fun voiceToken(frame: Envelope) = voice.answer(frame) // after a revocation nothing waits: dropped

        override fun weather(frame: Envelope) = this@HermesLink.weather.answer(frame) // no match: dropped

        override fun replyChannel(frame: Envelope) = if (revoked) Unit else this@HermesLink.replyChannel.answer(frame)

        override fun liveEnded() = this@HermesLink.replyChannel.ended() // the last values stay, no longer live

        /** Reads `lastRevocation` apart from the decision: `LinkStates.on` stores the result before `decided` runs. */
        private fun faultOf(decision: LinkDecision): LinkFault? =
            LinkFault.PERSIST_FAILED.takeIf { decision.revoked && states.lastRevocation?.persistFailed == true }
    }

    private companion object {
        const val MESSAGE_BUFFER = 64

        /** The backoff's first step: no path retries faster than once a second. */
        val MIN_RETRY: Duration = Duration.ofSeconds(1)
    }
}
