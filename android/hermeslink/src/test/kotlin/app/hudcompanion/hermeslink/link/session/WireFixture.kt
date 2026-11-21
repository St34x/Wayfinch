// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkDecision
import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.StateFixture
import app.hudcompanion.hermeslink.link.tls.LinkPlan
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.WelcomeBody
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A [LinkSession] against the T1.24a TLS MockWebServer: each [serve] answers one upgrade with a server [Script]
 * that runs on the server's `onOpen` and on each text frame it receives; [received] keeps those texts.
 */
class WireFixture(
    floor: Long = 0,
    welcomeTimeout: Duration = Duration.ofSeconds(WELCOME_SECONDS),
) {
    val tls = TlsFixture()
    val state = StateFixture()
    val log = CopyOnWriteArrayList<String>()
    val received = CopyOnWriteArrayList<String>()
    val decisions = LinkedBlockingQueue<LinkDecision>()

    /** The [LinkEvent] each decision was taken on, in the same order. */
    val endings = LinkedBlockingQueue<LinkEvent>()
    val welcomes = CopyOnWriteArrayList<WelcomeBody>()
    private val events =
        object : SessionEvents {
            override fun decided(
                decision: LinkDecision,
                event: LinkEvent,
            ) {
                endings.add(event)
                decisions.add(decision)
            }

            override fun welcomed(welcome: WelcomeBody) {
                welcomes.add(welcome)
            }
        }
    val setup = SessionSetup(Frames.hello, SeqFloor(floor), events, Duration.ofMillis(ACK_DELAY_MS), welcomeTimeout)
    val session = LinkSession(state.states, setup) { log.add(it) }

    /** What the server does: [opened] once per connection, [onText] per frame from the phone. */
    class Script(
        val opened: (WebSocket) -> Unit = {},
        val onText: (WebSocket, String) -> Unit = { _, _ -> },
    )

    /** A script that answers the `hello` with [frames], in one burst. */
    fun answerHello(vararg frames: String): Script =
        Script(onText = { socket, text -> if ("\"type\":\"hello\"" in text) frames.forEach { socket.send(it) } })

    fun start() = tls.serve()

    fun serve(script: Script) {
        tls.server.enqueue(MockResponse().withWebSocketUpgrade(ServerSide(script)))
    }

    fun plan(): LinkPlan.Connect = tls.planner().plan(tls.inputs(tls.server)) as LinkPlan.Connect

    /** The next decision, failing after 5 s. */
    fun decision(): LinkDecision = checkNotNull(decisions.poll(WAIT_SECONDS, TimeUnit.SECONDS)) { "no decision" }

    /** Every frame the session hands on, until none comes for [quiet]. */
    fun delivered(quiet: Duration = Duration.ofMillis(QUIET_MS)): List<Envelope> =
        runBlocking {
            val out = mutableListOf<Envelope>()
            while (true) {
                out += withTimeoutOrNull(quiet.toMillis()) { session.incoming.first() } ?: break
            }
            out
        }

    /** The `ack`s the server got, after waiting until no frame has arrived for [quiet]. */
    fun acks(quiet: Duration = Duration.ofMillis(QUIET_MS)): List<Long> {
        var seen = -1
        while (seen != received.size) {
            seen = received.size
            Thread.sleep(quiet.toMillis())
        }
        return Frames.acks(received)
    }

    fun shutdown() = tls.server.shutdown()

    private inner class ServerSide(
        private val script: Script,
    ) : WebSocketListener() {
        override fun onOpen(
            webSocket: WebSocket,
            response: Response,
        ) = script.opened(webSocket)

        override fun onMessage(
            webSocket: WebSocket,
            text: String,
        ) {
            received.add(text)
            script.onText(webSocket, text)
        }

        /** Answers the phone's close, so OkHttp does not wait out its close timeout (aiohttp would answer `1000`). */
        override fun onClosing(
            webSocket: WebSocket,
            code: Int,
            reason: String,
        ) {
            webSocket.close(code, null)
        }
    }

    private companion object {
        const val ACK_DELAY_MS = 300L
        const val QUIET_MS = 800L
        const val WAIT_SECONDS = 5L
        const val WELCOME_SECONDS = 10L
    }
}
