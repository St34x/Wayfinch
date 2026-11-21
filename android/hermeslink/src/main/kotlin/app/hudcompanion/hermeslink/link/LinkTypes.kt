// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.session.HelloInfo
import app.hudcompanion.hermeslink.link.session.SessionIo
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.state.LinkHop
import app.hudcompanion.hermeslink.link.state.LinkNetwork
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import app.hudcompanion.hermeslink.link.tls.LinkPlanner
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.time.Duration
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit

/** A fault the link shows as its error state; nothing is wiped because of either. */
public enum class LinkFault { FLAG_UNREADABLE, PERSIST_FAILED }

/** The server refused the `msg.in` [id] that `HermesLink.send` returned; [code]: `lane_forbidden`, `lane_unrouted`. */
public data class LaneRefusal(
    public val id: String,
    public val code: String,
)

/**
 * What PROTO-A shows: the link [state], whether a `welcome` is current, and the reason of an error state. [started]:
 * the link runs between `HermesLink.start()` and `stop()` or a revocation, so outside `REENROL` and `UPDATE_APP` an
 * attempt runs, a connection is live or the next wait is armed; false (the default) means nothing will try by itself,
 * e.g. a link that was never started because its service is not running (T1.375, rule L6). T1.393 (ARC-2): [hop] is
 * the failure class the last decided event named (null after a `welcome`, before any failure and where the state
 * alone speaks); [deniedInRow] counts the unmarked `403`s in a row (every other event and a `welcome` end the run),
 * capped at [DENIED_IN_ROW_REFUSED]. Neither field is a revocation signal or leads to a wipe.
 */
public data class LinkStatus(
    public val state: LinkState = LinkState.NO_CONNECTION,
    public val connected: Boolean = false,
    public val refused: RefuseReason? = null,
    public val fault: LinkFault? = null,
    public val started: Boolean = false,
    public val hop: LinkHop? = null,
    public val deniedInRow: Int = 0,
) {
    public val isError: Boolean get() = refused != null || fault != null

    /** The third unmarked `403` in a row: the row reads "Not accepted" (UX-LINK-30); the first two read as a hop. */
    public val refusedByDenials: Boolean get() = deniedInRow >= DENIED_IN_ROW_REFUSED
}

/** Unmarked `403`s in a row before the row reads refused (E03, UX-LINK-30). */
public const val DENIED_IN_ROW_REFUSED: Int = 3

/**
 * Runs [task] after [delay] without blocking the caller: the reconnect waits are scheduled, never slept. The facade
 * hands only tasks that catch their own failures, so an executor that swallows a throw ends no retry chain (T1.375).
 */
public fun interface WaitScheduler {
    public fun after(
        delay: Duration,
        task: Runnable,
    )
}

/**
 * The stores' view and the planner that turns it into a plan: the only way the facade learns a link URL. [network]
 * is the system's default-network view (ARC-2; the service's callback feeds it, T1.374); it only names the failure
 * class of an attempt that got no server answer and never changes what the link does.
 */
public class LinkSource(
    public val inputs: () -> LinkInputs,
    public val planner: LinkPlanner,
    public val network: () -> LinkNetwork = { LinkNetwork.VALIDATED },
)

/** What the facade is built from: the [source], the revoke wiring and the `hello` fields. */
public class LinkParts(
    public val source: LinkSource,
    public val revoke: RevokeWiring,
    public val hello: HelloInfo,
    public val log: SessionLog,
)

/** The clock, jitter, wait scheduler and collector dispatcher (never `Dispatchers.Unconfined`); tests replace them. */
public class LinkTiming(
    public val nanos: () -> Long = System::nanoTime,
    public val jitter: () -> Double = { ThreadLocalRandom.current().nextDouble() },
    public val waits: WaitScheduler = ExecutorWaits(),
    public val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /** The session's `welcome` timeout; module tests shorten it (T1.24h item 8). */
    internal var welcomeTimeout: Duration = Duration.ofSeconds(WELCOME_TIMEOUT_S)

    /** The session's socket seams; module tests replace them (T1.411: an OkHttp failure inside `open`). */
    internal var sessionIo: SessionIo = SessionIo()

    init {
        require(dispatcher !== Dispatchers.Unconfined) { "the link collector needs a real dispatcher" }
    }
}

/** The session's default `welcome` timeout (T1.24b). */
private const val WELCOME_TIMEOUT_S = 10L

/** Schedules in nanoseconds: a wait truncated to milliseconds could fire before a hold ends (REV SF-12, SEC N-6). */
private class ExecutorWaits : WaitScheduler {
    private val pool =
        ScheduledThreadPoolExecutor(1, ThreadFactory { Thread(it, "link-retry").apply { isDaemon = true } }).apply {
            setKeepAliveTime(1, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
            removeOnCancelPolicy = true
        }

    override fun after(
        delay: Duration,
        task: Runnable,
    ) {
        pool.schedule(task, delay.toNanos(), TimeUnit.NANOSECONDS)
    }
}
