// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import app.hudcompanion.hermeslink.link.tls.LinkPlan
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import app.hudcompanion.protocol.revoke.RevocationSignal
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * SAT-PL-56 and the [LinkEvents.failure] adapter over a real TLS MockWebServer: what OkHttp's `onFailure` reports
 * becomes the [LinkEvent] that [LinkStates] takes.
 */
class LinkFailureTest {
    private val tls = TlsFixture()

    @AfterEach
    fun stop() = tls.server.shutdown()

    /** The event `onFailure` gives for one upgrade to [fixture]'s server; the upgrade never opens in these tests. */
    private fun eventOf(fixture: TlsFixture): LinkEvent {
        val connect = fixture.planner().plan(fixture.inputs(fixture.server)) as LinkPlan.Connect
        val event = CompletableFuture<LinkEvent>()
        val listener =
            object : WebSocketListener() {
                override fun onOpen(
                    webSocket: WebSocket,
                    response: Response,
                ) {
                    event.completeExceptionally(AssertionError("the upgrade opened"))
                }

                override fun onFailure(
                    webSocket: WebSocket,
                    t: Throwable,
                    response: Response?,
                ) {
                    event.complete(LinkEvents.failure(t, response))
                }
            }
        val socket = connect.client.newWebSocket(connect.request, listener)
        return try {
            event.get(WAIT_SECONDS, TimeUnit.SECONDS)
        } finally {
            socket.cancel()
        }
    }

    private fun assertBackoffNoHook(
        event: LinkEvent,
        what: String,
    ) {
        assertEquals(LinkEvent.Lost, event, what)
        val f = StateFixture()
        assertEquals(LinkDecision(LinkState.NO_CONNECTION, Next.Backoff()), f.states.on(event), what)
        assertTrue(f.nothingRan(), "$what: no Revoked, no hook")
        assertTrue(f.states.mayConnect(), "$what: a next attempt after backoff")
    }

    @Test
    fun `SAT-PL-56 a TLS handshake failure is no revocation and backs off`() {
        tls.serve(protocols = arrayOf("TLSv1.2"))
        assertBackoffNoHook(eventOf(tls), "TLS 1.2-only server")
    }

    @Test
    fun `SAT-PL-56 a connection closed before any HTTP status is no revocation and backs off`() {
        listOf(SocketPolicy.DISCONNECT_AT_START, SocketPolicy.DISCONNECT_AFTER_REQUEST).forEach { policy ->
            val local = TlsFixture()
            try {
                local.serve()
                // OkHttp retries a failed connection on another route: every attempt meets the same close
                repeat(ATTEMPTS) { local.server.enqueue(MockResponse().setSocketPolicy(policy)) }
                assertBackoffNoHook(eventOf(local), policy.name)
            } finally {
                local.server.shutdown()
            }
        }
    }

    @Test
    fun `T1_393 a server certificate the stored trust does not cover is unverified, backs off and runs nothing`() {
        val cases =
            listOf<Pair<String, (TlsFixture) -> Unit>>(
                "leaf under an unrelated root" to { it.serve(signer = it.unrelatedRoot) },
                "leaf for another host" to { it.serve(san = "other.invalid") },
            )
        cases.forEach { (name, serve) ->
            val local = TlsFixture()
            try {
                serve(local)
                val event = eventOf(local)
                assertEquals(LinkEvent.Unreached(LinkHop.UNVERIFIED), event, name)
                val f = StateFixture()
                assertEquals(LinkDecision(LinkState.NO_CONNECTION, Next.Backoff()), f.states.on(event), name)
                assertTrue(f.nothingRan(), "$name: no Revoked, no hook")
            } finally {
                local.server.shutdown()
            }
        }
    }

    @Test
    fun `the edge's 403 off the wire is Revoked only with its exact media type and bytes`() {
        tls.serve()
        val json = "application/json"
        val short = """{"error":"device_revoke"}"""
        val more = """{"error":"device_revoked1"}"""
        val edge =
            listOf(
                EdgeCase("marked", json, MARKED, RevocationSignal.Revoked),
                EdgeCase("text/html", "text/html", MARKED, RevocationSignal.AccessDenied),
                EdgeCase("one byte short", json, short, RevocationSignal.AccessDenied),
                EdgeCase("one byte more", json, more, RevocationSignal.AccessDenied),
            )
        edge.forEach { tls.server.enqueue(edge403(it.type, it.body)) }
        edge.forEach { assertEquals(LinkEvent.Refused(403, it.signal, null), eventOf(tls), it.name) }
    }

    private class EdgeCase(
        val name: String,
        val type: String,
        val body: String,
        val signal: RevocationSignal,
    )

    /** What nginx writes for `return 403 '<body>'`: status line, one media type, `Connection: close`, the close. */
    private fun edge403(
        contentType: String,
        body: String,
    ): MockResponse =
        MockResponse()
            .setStatus("HTTP/1.1 403 Forbidden")
            .setHeader("Content-Type", contentType)
            .setHeader("Connection", "close")
            .setBody(body)
            .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)

    @Test
    fun `a refused upgrade carries its status, the marker reading and Retry-After from the wire`() {
        tls.serve()
        val json = "application/json"
        tls.server.enqueue(MockResponse().setResponseCode(403).setHeader("Content-Type", json).setBody(MARKED))
        tls.server.enqueue(MockResponse().setResponseCode(403).setHeader("Content-Type", "text/plain").setBody(MARKED))
        tls.server.enqueue(
            MockResponse().setResponseCode(503).setHeader("Retry-After", "5").setBody("""{"error":"unavailable"}"""),
        )
        tls.server.enqueue(MockResponse().setResponseCode(401).setHeader("Content-Type", json))
        val expected =
            listOf(
                LinkEvent.Refused(403, RevocationSignal.Revoked, null),
                LinkEvent.Refused(403, RevocationSignal.AccessDenied, null),
                LinkEvent.Refused(503, RevocationSignal.NotRevoked, Duration.ofSeconds(5)),
                LinkEvent.Refused(401, RevocationSignal.NotRevoked, null),
            )
        expected.forEach { assertEquals(it, eventOf(tls)) }
    }
}

private const val WAIT_SECONDS = 10L
private const val ATTEMPTS = 4
