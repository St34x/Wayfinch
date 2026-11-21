// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.typeName
import app.hudcompanion.hermeslink.link.tls.LINK_CONNECTION_SPEC
import app.hudcompanion.hermeslink.link.tls.platformTrustManager
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerBody
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolRequest
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.enroll.EnrolmentRefusal
import app.hudcompanion.protocol.enroll.proofBytes
import okhttp3.Call
import okhttp3.CertificatePinner
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * What one enrolment POST came to (T1.23b), handed to the result handling (T1.23e). Never carries the one-time code
 * or the request body. [Answered] holds the mapped answer: for `Issued` the device certificate, token and device id
 * (its `toString` shows the device id only), else a failure kind only. [NoAnswer] holds a type name, [NotSent] a
 * reason. The phase (T1.389, ARC-7): [NotSent] means no byte of the request left (the code is kept), [NoAnswer] and
 * [Answered] that it did (the code may be used).
 */
public sealed interface EnrolOutcome {
    /**
     * The server answered: the status and, for a `200` only, the body, mapped by [EnrolAnswer.of]. [retryAfter] is the
     * busy wait of a `429` / `503` (`Retry-After` delta-seconds, at most `MAX_RETRY_AFTER`), else zero (T1.389).
     */
    public data class Answered(
        public val answer: EnrolAnswer,
        public val retryAfter: Duration = Duration.ZERO,
    ) : EnrolOutcome

    /**
     * No answer after the request left (T1.389: headers started): a dropped connection or, [timedOut], the read or
     * call wait ran out. The server may have read the code, so it is never resent by the client (the code is
     * single-use); [errorType] is the exception's type name only.
     */
    public data class NoAnswer(
        public val errorType: String,
        public val timedOut: Boolean = false,
    ) : EnrolOutcome

    /**
     * Nothing was sent, so the code is not spent: a hand-built payload that `EnrolmentPayload.parse` would not give
     * for its origin, host or pins (SEC S-1, N-a), [reason] `BAD_PINS` or `BAD_ORIGIN` (a `host` that is not the
     * origin's host is `BAD_ORIGIN`, even when the origin itself is valid); or a failure before the request left
     * (T1.389): `OFFLINE` (no network, DNS, connect) or `UNVERIFIED` (the TLS handshake or a pin refused).
     */
    public data class NotSent(
        public val reason: String,
    ) : EnrolOutcome

    /** [EnrolClient.cancel] stopped the send (T1.389, E97): the socket is closed; the code may be used. */
    public data object Cancelled : EnrolOutcome
}

/**
 * Why [payload] must not be sent, or null (SEC S-1, N-a): `EnrolmentPayload.parse` never gives such a payload, but
 * `Parsed` has a public constructor. The check is the parser's own (`EnrolmentPayload.originAndPinsRefusal`, no
 * second rule set): the origin exactly as the parser gives it, the `host` exactly the origin's host (as
 * `HttpsOrigin.parse` gives it), 1..8 distinct pins, each `sha256/` and canonical padded base64 of exactly 32 bytes.
 * A refused origin or host is `BAD_ORIGIN`.
 */
internal fun unsendable(payload: EnrolmentPayload.Parsed): String? =
    when (EnrolmentPayload.originAndPinsRefusal(payload)) {
        null -> null
        EnrolmentRefusal.BAD_PINS -> "BAD_PINS"
        else -> "BAD_ORIGIN"
    }

/**
 * [payload] with a copy of its pin list taken in one read (`ArrayList(Collection)` makes one `toArray()` call), so a
 * list whose `toArray()` is atomic (a `CopyOnWriteArrayList`, a synchronized list) cannot make the copy throw when
 * another thread changes it; `toList()` reads a one-pin list twice (`size`,
 * `get(0)`). A list whose own `size`, `get` or `toArray()` throws still throws here (SEC T1.23j I-1).
 */
private fun snapshot(payload: EnrolmentPayload.Parsed): EnrolmentPayload.Parsed =
    payload.copy(pins = ArrayList(payload.pins))

private const val UNSENDABLE = "unsendable payload"
private const val NOT_PINNED = "request is not https to the pinned host"

/**
 * The enrolment transport (T1.23b; SAT-PL-44, 45, 47): `POST <origin>/enroll` of the T1.23c body, exactly once, over a
 * client pinned to the payload pins for the payload host (root pins accepted), TLS 1.3 only ([LINK_CONNECTION_SPEC],
 * threat model PT12, as the link), with no retry on a connection failure,
 * a one-shot body, no redirects, no `Cache`, no cookie jar and a read wait of at least 360 s (the signer holds the
 * request up to 330 s). It posts only to `EnrolmentPayload.Parsed.origin` + `/enroll` and adds no origin rule of its
 * own: [send] and [client] re-run the parser's origin and pin check for a hand-built payload. It never starts an
 * attempt by itself: the key comes from `DeviceKeys.newEnrolmentKey()` after the user's tap.
 * [log] gets codes and type names only, never the code, body, token or certificate. [send] blocks: call it off the
 * main thread.
 */
public class EnrolClient internal constructor(
    private val log: EnrolAnswerLog,
    private val trustManager: X509TrustManager,
    private val wait: Duration,
) {
    /** The shipped client: the platform roots and the full [ENROL_WAIT]. */
    public constructor(log: EnrolAnswerLog) : this(log, platformTrustManager(), ENROL_WAIT)

    private val running = AtomicReference<Call?>(null)

    @Volatile
    private var stopped = false

    /**
     * Stops the send that runs now, or the next one before it starts (T1.389, ARC-7 E97 "Codes don't match"): its
     * socket is closed and it gives [EnrolOutcome.Cancelled]. A send whose answer has arrived is not undone. The stop
     * holds until [arm], which the attempt calls before it sends; any thread.
     */
    public fun cancel() {
        stopped = true
        running.get()?.cancel()
    }

    /** Clears a stop of an earlier attempt; `EnrolAttempt` calls it at the start of each attempt. */
    internal fun arm() {
        stopped = false
    }

    /**
     * The body for [payload] signed by [key] (T1.23c proof bytes over `Parsed.code` and the key's SPKI); the screen
     * shows its `fingerprint` while [send] waits. Null when the code has not the shape (`BAD_CODE`, only a hand-built
     * payload), the key cannot sign (`NOT_SIGNED`) or the body is refused: one line `enrol_prepare outcome=<code>` (a
     * code only) is logged and nothing is sent. A Keystore exception other than the two caught ones
     * escapes (fail closed, nothing sent; the caller logs its type name only).
     */
    public fun prepare(
        payload: EnrolmentPayload.Parsed,
        key: EnrolmentKey,
    ): EnrolRequest.Ready? {
        val spki = key.spkiDer()
        val proof = proofBytes(payload.code, spki)
        val signature = proof?.let { signed(key, it) }
        val request = signature?.let { EnrolRequest.of(spki, payload.code, it) }
        if (request !is EnrolRequest.Ready) {
            val unsigned = if (proof == null) "BAD_CODE" else "NOT_SIGNED" // no proof bytes: a hand-built bad code
            val reason = (request as? EnrolRequest.Refused)?.reason?.name ?: unsigned
            log.code("enrol_prepare outcome=$reason")
        }
        return request as? EnrolRequest.Ready
    }

    /**
     * Posts [request] to `Parsed.origin` + `/enroll` once and maps the answer; blocks until an answer or a failure.
     * A hand-built [payload] whose origin or pins the parser would not give (`EnrolmentPayload.originAndPinsRefusal`:
     * an origin with a path, query, fragment, user info, port or host the parser refuses, a `host` that is not the
     * origin's host, or not 1..8 distinct canonical `sha256/` pins of 32 bytes) is [EnrolOutcome.NotSent] with no
     * DNS lookup, socket or request (SEC S-1, N-a): without this check an empty pin list would fall back to the system
     * roots. It reads the pin list once (one `toArray()` copy, checked and then pinned), so a list changed between
     * reads does not make it throw: a list emptied during that read gives `NotSent(BAD_PINS)`. A list whose own
     * `size`, `get` or `toArray()` throws still throws out of `send`, before any DNS lookup or request (SEC I-1).
     */
    public fun send(
        payload: EnrolmentPayload.Parsed,
        request: EnrolRequest.Ready,
    ): EnrolOutcome {
        val checked = snapshot(payload)
        unsendable(checked)?.let { reason ->
            log.code("enrol_send refused reason=$reason")
            return EnrolOutcome.NotSent(reason)
        }
        val post =
            Request
                .Builder()
                .url(checked.origin + ENROL_PATH)
                .post(OneShotJsonBody(request.body))
                .build()
        return exchange(client(checked), post)
    }

    /**
     * Runs [post] once on [client] and maps the answer; then closes every idle connection of the client's pool (REV
     * N3): a new client per send, so nothing reuses the pinned socket, and it must not stay open up to 5 min. A [post]
     * that is not `https`, or to a host that [client] does not pin (or on a client with no pins), throws
     * [IllegalStateException] before any call: the pinner holds pins for one host only, so another host would fall
     * back to the system roots, and the pinner is not consulted for cleartext. A failure is classified by its phase
     * ([failedSend], [RequestLeft]): before the request left [EnrolOutcome.NotSent], after it
     * [EnrolOutcome.NoAnswer], after [cancel] [EnrolOutcome.Cancelled]; the log line stays `enrol_no_answer`.
     */
    internal fun exchange(
        client: OkHttpClient,
        post: Request,
    ): EnrolOutcome {
        val pinned = client.certificatePinner.pins
        check(post.isHttps && pinned.isNotEmpty() && pinned.all { it.pattern == post.url.host }) { NOT_PINNED }
        val watch = RequestLeft()
        val call =
            client
                .newBuilder()
                .eventListener(watch)
                .build()
                .newCall(post)
        running.set(call)
        if (stopped) call.cancel()
        return try {
            call.execute().use(::answered)
        } catch (e: IOException) {
            log.code("enrol_no_answer error=${typeName(e)}")
            failedSend(e, watch.left, stopped)
        } finally {
            running.compareAndSet(call, null)
            client.connectionPool.evictAll()
        }
    }

    /**
     * The client for [payload]: its pinner holds the payload pins, and only those, for the payload host only. It runs
     * [unsendable] itself on a copy of the pin list (SEC N-b), so no path builds a client without 1..8 `sha256/` pins
     * (an empty pinner would fall back to the system roots): a payload [send] refuses throws
     * [IllegalStateException] with a fixed message.
     */
    internal fun client(payload: EnrolmentPayload.Parsed): OkHttpClient {
        val checked = snapshot(payload)
        check(unsendable(checked) == null) { UNSENDABLE }
        val host = checked.origin.toHttpUrl().host
        val pins = CertificatePinner.Builder()
        checked.pins.forEach { pins.add(host, it) }
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(trustManager), null)
        return OkHttpClient
            .Builder()
            .sslSocketFactory(context.socketFactory, trustManager)
            .connectionSpecs(listOf(LINK_CONNECTION_SPEC))
            .certificatePinner(pins.build())
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .cache(null)
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(STEP_WAIT)
            .writeTimeout(STEP_WAIT)
            .readTimeout(wait)
            .callTimeout(wait + STEP_WAIT + STEP_WAIT)
            .build()
    }

    /** A non-`200` answer is closed unread: [EnrolAnswer.of] calls the body port for a `200` only. */
    private fun answered(response: Response): EnrolOutcome {
        val body = EnrolAnswerBody { limit -> readAtMost(response, limit) }
        val answer = EnrolAnswer.of(response.code, body, log)
        return EnrolOutcome.Answered(answer, retryAfter(answer, response.header(RETRY_AFTER)))
    }

    private fun readAtMost(
        response: Response,
        limit: Int,
    ): ByteArray {
        val source = response.body?.source() ?: return ByteArray(0)
        source.request(limit.toLong())
        return source.buffer.readByteArray(minOf(limit.toLong(), source.buffer.size))
    }

    private fun signed(
        key: EnrolmentKey,
        proof: ByteArray,
    ): ByteArray? = guardedSign(log) { key.sign(proof) }

    public companion object {
        /** The read wait of the POST: at least the signer's 330 s hold plus margin (task text: >= 360 s). */
        public val ENROL_WAIT: Duration = Duration.ofSeconds(360)
        private val STEP_WAIT: Duration = Duration.ofSeconds(30)
        private const val ENROL_PATH = "/enroll"
        private const val RETRY_AFTER = "Retry-After"
    }
}
