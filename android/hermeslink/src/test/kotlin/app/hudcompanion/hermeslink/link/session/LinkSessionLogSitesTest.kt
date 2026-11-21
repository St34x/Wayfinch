// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.MARKED
import app.hudcompanion.protocol.generated.HelloGlasses
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** SAT-PL-65 for every log site of the session: a planted token, reason, body, header and frame text never reach it. */
class LinkSessionLogSitesTest {
    private fun logOf(
        rig: SessionRig = SessionRig(),
        run: SessionRig.() -> Unit,
    ): List<String> {
        assertTrue(rig.open())
        rig.run()
        return rig.log.toList()
    }

    private fun SessionRig.welcomed() {
        upgrade()
        text(Frames.welcome(1, maxFrame = SMALL_MAX))
    }

    private fun refused(frameText: String = PLANTED) =
        """{"v":1,"id":"01JABCDEFGHJKMNPQRSTVWXYZ0","ts":"2026-10-26T10:00:00Z","type":"msg.out","seq":1,""" +
            """"body":{"text":"$frameText"}}"""

    @Test
    fun `each end reason logs one fixed line and never the frame text that caused it`() {
        val scenarios =
            mapOf<String, SessionRig.() -> Unit>(
                "link: refused not_welcomed" to { upgrade().also { text(Frames.msgOut(1, PLANTED)) } },
                "link: ended second_welcome" to { welcomed().also { text(Frames.welcome(1)) } },
                "link: ended over_max_frame" to { welcomed().also { text(Frames.msgOut(1, PLANTED.repeat(BIG))) } },
                "link: ended binary_frame" to { welcomed().also { binary() } },
            )
        scenarios.forEach { (expected, run) ->
            val log = logOf(run = run)
            assertEquals(expected, log.last(), "last line")
            assertFalse(log.any { PLANTED in it }, "planted text in $log")
        }
    }

    @Test
    fun `a frame the codec refuses logs the rule name only`() {
        val log = logOf { welcomed().also { text(refused()) } }
        assertTrue(log.last().startsWith("link: ended frame_refused "), log.toString())
        assertTrue(GRAMMAR.matches(log.last()), log.last())
        assertFalse(log.any { PLANTED in it })
    }

    @Test
    fun `QA F6 - a hello the codec refuses logs send_refused with the rule name only and sends nothing`() {
        val rig = SessionRig(hello = HelloInfo("0.1.0", "planted hash!", HelloGlasses("G2", "1.2.3")))
        val log = logOf(rig) { upgrade() }
        assertTrue(SEND_REFUSED.matches(log.last()), log.toString())
        assertTrue(GRAMMAR.matches(log.last()), log.last())
        assertFalse(log.any { "planted" in it })
        assertEquals(emptyList<String>(), rig.socket.sent.toList())
        assertTrue(rig.socket.cancelled)
        assertEquals(1, rig.decisions.size)
    }

    @Test
    fun `close reasons, failure messages, bodies and headers stay out of the log`() {
        val scenarios =
            mapOf<String, SessionRig.() -> Unit>(
                "link: closed 1001" to { closing(GOING_AWAY, PLANTED) },
                "link: lost" to { failed(PLANTED) },
                "link: refused 500" to { failed(PLANTED, response(INTERNAL, """{"error":"$PLANTED"}""", PLANTED)) },
                "link: refused 429" to { failed(PLANTED, response(TOO_MANY, PLANTED, retryAfter = PLANTED)) },
                "link: refused 403 unmarked" to { failed(PLANTED, response(FORBIDDEN, """{"error":"$PLANTED"}""")) },
                "link: refused 403 marked" to { failed(PLANTED, response(FORBIDDEN, MARKED)) },
                "link: refused 401" to { failed(PLANTED, response(UNAUTHORIZED, PLANTED)) },
            )
        scenarios.forEach { (expected, run) ->
            val log = logOf(run = run)
            assertEquals(expected, log.last(), "last line")
            assertTrue(log.all { GRAMMAR.matches(it) && PLANTED !in it }, log.toString())
        }
    }

    @Test
    fun `OkHttp's Request toString prints the bearer token, so no log line may print a request or a plan`() {
        val wire = WireFixture()
        wire.start()
        try {
            val request = wire.plan().request
            assertTrue(wire.tls.token.value in request.toString(), "OkHttp now redacts: relax the source rule")
        } finally {
            wire.shutdown()
        }
    }

    private companion object {
        const val PLANTED = "planted-text-5c2e"
        const val SMALL_MAX = 300L
        const val BIG = 40
        const val GOING_AWAY = 1001
        const val INTERNAL = 500
        const val TOO_MANY = 429
        const val FORBIDDEN = 403
        const val UNAUTHORIZED = 401
        val WORDS =
            listOf(
                """upgrade \d{3}""",
                "welcome",
                "lost",
                """closed \d{4}""",
                """refused \d{3}( (un)?marked)?""",
                "refused not_welcomed",
                """ended [a-z_]+( [a-z_.]+)?""",
            )
        val GRAMMAR = Regex("""link: (${WORDS.joinToString("|")})""")
        val SEND_REFUSED = Regex("""link: ended send_refused [a-z_]+""")
    }
}
