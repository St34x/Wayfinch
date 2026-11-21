// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.typeName
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolFailure
import okhttp3.Call
import okhttp3.EventListener
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** [EnrolOutcome.NotSent] reason (T1.389, E32): no connection, DNS or connect refused before the request left. */
internal const val NOT_SENT_OFFLINE = "OFFLINE"

/** [EnrolOutcome.NotSent] reason (T1.389, E26): the TLS handshake or the pins refused before the request left. */
internal const val NOT_SENT_UNVERIFIED = "UNVERIFIED"

/** The longest Retry-After wait (T1.389): a larger value waits this long, so no answer locks Try again for hours. */
internal val MAX_RETRY_AFTER: Duration = Duration.ofMinutes(MAX_RETRY_AFTER_MIN)

private const val MAX_RETRY_AFTER_MIN = 10L

private val DELTA_SECONDS = Regex("[0-9]{1,9}")

/**
 * Whether the request left (T1.389, ARC-7): set when OkHttp starts writing the request headers, that is after DNS,
 * connect, the TLS handshake and the pin check. Before that no byte of the request (and so not the code) reached
 * the socket; after it the server may have read the code, so the phase counts as sent even if the write then fails.
 */
internal class RequestLeft : EventListener() {
    @Volatile
    var left: Boolean = false
        private set

    override fun requestHeadersStart(call: Call) {
        left = true
    }
}

/**
 * The outcome of a send that failed with [e]: [EnrolOutcome.Cancelled] when [stopped] (a cancel of the attempt); else
 * [EnrolOutcome.NotSent] when the request never [left] (the code is not spent: [NOT_SENT_UNVERIFIED] for a refused
 * handshake or pin, [NOT_SENT_OFFLINE] for anything else); else [EnrolOutcome.NoAnswer], `timedOut` for a read or
 * call timeout (an [InterruptedIOException]).
 */
internal fun failedSend(
    e: IOException,
    left: Boolean,
    stopped: Boolean,
): EnrolOutcome {
    val refused = e is SSLPeerUnverifiedException || e is SSLHandshakeException
    return when {
        stopped -> EnrolOutcome.Cancelled
        !left -> EnrolOutcome.NotSent(if (refused) NOT_SENT_UNVERIFIED else NOT_SENT_OFFLINE)
        else -> EnrolOutcome.NoAnswer(typeName(e), timedOut = e is InterruptedIOException)
    }
}

/**
 * The wait of a busy answer (`429`, `503`; T1.389, E31a): the `Retry-After` delta-seconds, at most [MAX_RETRY_AFTER];
 * zero for any other answer, a missing header or a value that is not 1..9 ASCII digits (an HTTP-date included: the
 * phone's clock is not trusted for it).
 */
internal fun retryAfter(
    answer: EnrolAnswer,
    header: String?,
): Duration {
    val busy = answer is EnrolAnswer.Failed && answer.kind in BUSY_KINDS
    val seconds = header?.trim()?.takeIf { busy && DELTA_SECONDS.matches(it) }?.toLong() ?: return Duration.ZERO
    return minOf(Duration.ofSeconds(seconds), MAX_RETRY_AFTER)
}

private val BUSY_KINDS = setOf(EnrolFailure.RATE_LIMITED, EnrolFailure.UNAVAILABLE)

/**
 * The stops of `EnrolAttempt` (T1.389, E97), keyed by the attempt's key alias (fresh per attempt): [stop] records the
 * alias first and then cancels [port]'s send if that alias runs now; [running] marks the alias as running and clears
 * an earlier attempt's stop on [port] ([EnrolPort.arm]) before [block], so a stop that comes before the send is seen
 * by [stopped] and one that comes after it reaches the send. The alias is forgotten when [block] returns.
 */
internal class AttemptStops(
    private val port: EnrolPort,
) {
    private val stops: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var current: String? = null

    fun stop(alias: String) {
        stops += alias
        if (current == alias) port.cancel()
    }

    fun stopped(alias: String): Boolean = alias in stops

    fun <T> running(
        alias: String,
        block: () -> T,
    ): T {
        current = alias
        port.arm()
        try {
            return block()
        } finally {
            current = null
            stops -= alias
        }
    }
}
