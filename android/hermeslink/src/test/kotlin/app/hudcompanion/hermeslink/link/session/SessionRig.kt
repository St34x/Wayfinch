// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkDecision
import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.StateFixture
import app.hudcompanion.hermeslink.link.tls.LinkPlan
import app.hudcompanion.protocol.codec.decodeIncoming
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.WelcomeBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okio.ByteString
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** A [LinkSession] whose sockets are [RecordingSocket]s and whose OkHttp callbacks the test calls by hand. */
internal class SessionRig(
    floor: Long = 0,
    ackDelayMillis: Long = 50,
    hello: HelloInfo = Frames.hello,
    welcomeMillis: Long = 10_000,
) {
    val fx = StateFixture()
    val log = CopyOnWriteArrayList<String>()
    val decisions = CopyOnWriteArrayList<LinkDecision>()

    /** The [LinkEvent] each decision was taken on, in the same order. */
    val endings = CopyOnWriteArrayList<LinkEvent>()
    val welcomes = CopyOnWriteArrayList<WelcomeBody>()

    /** The `voice.token` frames the session handed to its owner (T1.445). */
    val voiceTokens = CopyOnWriteArrayList<Envelope>()
    val floor = SeqFloor(floor)

    /** Runs inside the owner's `decided`, after the decision is recorded. */
    @Volatile
    var whenDecided: () -> Unit = {}

    /** Runs on the reader thread before each text frame is decoded (a test can hold the reader there). */
    @Volatile
    var beforeDecode: (String) -> Unit = {}

    /** Wraps each task of the session's timer; the wrapper runs inside the task's future (a test can hold it there). */
    @Volatile
    var timed: (Runnable) -> Runnable = { it }

    /** The next `io.open` throws, as `newWebSocket` could. */
    @Volatile
    var failNextOpen = false
    private val opened = CopyOnWriteArrayList<Pair<LinkConnection, RecordingSocket>>()
    private val request = Request.Builder().url("https://example.com/ws").build()
    private val plan = LinkPlan.Connect(OkHttpClient(), request)
    private val events =
        object : SessionEvents {
            override fun decided(
                decision: LinkDecision,
                event: LinkEvent,
            ) {
                endings.add(event)
                decisions.add(decision)
                whenDecided()
            }

            override fun welcomed(welcome: WelcomeBody) {
                welcomes.add(welcome)
            }

            override fun voiceToken(frame: Envelope) {
                voiceTokens.add(frame)
            }
        }
    val session =
        LinkSession(
            fx.states,
            SessionSetup(
                hello,
                this.floor,
                events,
                ackDelay = Duration.ofMillis(ackDelayMillis),
                welcomeTimeout = Duration.ofMillis(welcomeMillis),
            ),
            { log.add(it) },
            SessionIo(
                decode = { text ->
                    beforeDecode(text)
                    decodeIncoming(text)
                },
                open = { _, listener ->
                    if (failNextOpen) {
                        failNextOpen = false
                        error("planted open failure")
                    }
                    RecordingSocket().also { opened += (listener as LinkConnection) to it }
                },
                timed = { timed(it) },
            ),
        )

    val socket get() = opened.last().second
    val sockets get() = opened.map { it.second }
    val connection get() = opened.last().first
    val connections get() = opened.size

    fun open(): Boolean = session.open(plan)

    fun openAfterTap(): Boolean = session.openAfterTap(plan)

    /** OkHttp's `onOpen` with the 101. */
    fun upgrade() = connection.onOpen(socket, response(UPGRADED))

    fun text(vararg frames: String) = frames.forEach { connection.onMessage(socket, it) }

    fun binary() = connection.onMessage(socket, ByteString.EMPTY)

    fun closing(
        code: Int,
        reason: String = "",
    ) = connection.onClosing(socket, code, reason)

    fun closed(
        code: Int,
        reason: String = "",
    ) = connection.onClosed(socket, code, reason)

    fun failed(
        message: String = "lost",
        response: Response? = null,
    ) = connection.onFailure(socket, IOException(message), response)

    fun acks(): List<Long> = Frames.acks(socket.sent.toList())

    fun response(
        code: Int,
        body: String = "",
        retryAfter: String? = null,
    ): Response =
        Response
            .Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("m")
            .header("Content-Type", "application/json")
            .apply { retryAfter?.let { header("Retry-After", it) } }
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    /** Polls until [wanted] holds for the socket's acks or [millis] pass; returns the acks then. */
    fun acksWhen(
        millis: Long = WAIT_MILLIS,
        wanted: (List<Long>) -> Boolean,
    ): List<Long> {
        val end = System.nanoTime() + Duration.ofMillis(millis).toNanos()
        while (!wanted(acks()) && System.nanoTime() < end) Thread.sleep(POLL_MILLIS)
        return acks()
    }

    /** A WebSocket that records what the phone sends and how it was ended. */
    class RecordingSocket : WebSocket {
        val sent = CopyOnWriteArrayList<String>()
        val closes = CopyOnWriteArrayList<Int>()

        @Volatile
        var cancelled = false

        fun types(): List<String> =
            sent.map {
                TYPE
                    .find(it)
                    ?.groupValues
                    ?.get(1)
                    .orEmpty()
            }

        override fun request(): Request = Request.Builder().url("https://example.com/ws").build()

        override fun queueSize(): Long = 0

        override fun send(text: String): Boolean = sent.add(text)

        override fun send(bytes: ByteString): Boolean = false

        override fun close(
            code: Int,
            reason: String?,
        ): Boolean = closes.add(code)

        override fun cancel() {
            cancelled = true
        }

        private companion object {
            val TYPE = Regex(""""type":"([a-z.]+)"""")
        }
    }

    private companion object {
        const val UPGRADED = 101
        const val WAIT_MILLIS = 3_000L
        const val POLL_MILLIS = 10L
    }
}
