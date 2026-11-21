// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.MARKED
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SAT-PL-65 with security N-4 of T1.24a: a full session (welcome, a frame with planted text, ping, a close with a
 * planted reason, an unmarked and a marked `403` with planted bodies) over a plan whose request holds the planted
 * token. The log holds status and close codes, "marked"/"unmarked" and fixed words only.
 */
class LinkSessionLogTest {
    private val wire = WireFixture(floor = 5)

    @AfterEach
    fun stop() = wire.shutdown()

    private fun refused(body: String): MockResponse =
        MockResponse().setResponseCode(FORBIDDEN).setHeader("Content-Type", "application/json").setBody(body)

    private fun runFullSession(): List<String> {
        wire.start()
        val opening = listOf(Frames.welcome(6), Frames.msgOut(6), Frames.ping())
        wire.serve(
            WireFixture.Script(onText = { socket, text ->
                if ("\"type\":\"hello\"" in text) opening.forEach(socket::send)
                if ("\"type\":\"pong\"" in text) socket.close(GOING_AWAY, PLANTED_REASON)
            }),
        )
        wire.tls.server.enqueue(refused("""{"error":"$PLANTED_BODY"}"""))
        wire.tls.server.enqueue(refused(MARKED))
        val plan = wire.plan()
        assertTrue(wire.tls.token.value in plan.request.header("Authorization").orEmpty(), "token not planted")
        repeat(ROUNDS) {
            assertTrue(wire.session.open(plan), "round $it")
            wire.decision()
        }
        return wire.log.toList()
    }

    @Test
    fun `SAT-PL-65 the log of a full session holds codes and marked or unmarked only`() {
        val log = runFullSession()
        val text = log.joinToString("\n")
        assertFalse(wire.tls.token.value in text, "token in the log")
        listOf(Frames.PLANTED_TEXT, PLANTED_REASON, PLANTED_BODY).forEach { assertFalse(it in text, "planted: $it") }
        assertEquals(emptyList<String>(), log.filterNot { GRAMMAR.matches(it) }, "lines outside the grammar")
        val expected = listOf("link: welcome", "link: closed 1001", "link: refused 403 unmarked")
        (expected + "link: refused 403 marked").forEach { assertTrue(it in log, "missing: $it in $log") }
        assertEquals(LinkState.REVOKED, wire.state.states.state)
    }

    private companion object {
        const val FORBIDDEN = 403
        const val GOING_AWAY = 1001
        const val ROUNDS = 3
        const val PLANTED_REASON = "planted-close-reason-81b0"
        const val PLANTED_BODY = "planted-403-body-77c4"
        const val WORDS = """upgrade \d{3}|welcome|lost|closed \d{4}|refused \d{3}( (un)?marked)?"""
        val GRAMMAR = Regex("""link: ($WORDS|ended [a-z_]+( [a-z_]+)?)""")
    }
}
