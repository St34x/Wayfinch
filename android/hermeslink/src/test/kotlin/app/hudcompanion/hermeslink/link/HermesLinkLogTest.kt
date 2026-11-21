// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.state.LinkState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Security G3 (T1.24b gate round 2): the SAT-PL-65 log capture over `HermesLink` itself, the backstop for the
 * name-based source scans. `start()`, a frame, `send(text)`, `stop()`, then a revocation: only codes and
 * "marked"/"unmarked", never the token, the frame text or the typed text.
 */
class HermesLinkLogTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    @Test
    fun `SAT-PL-65 the facade's log holds no token, frame text or typed text`() {
        rig.script {
            it.send(Frames.welcome(1))
            it.send(Frames.msgOut(1))
        }
        rig.link.start()
        val first = runBlocking { withTimeout(TimeUnit.SECONDS.toMillis(WAIT)) { rig.link.messages.first() } }
        assertEquals(Frames.PLANTED_TEXT, first.text)
        assertNotNull(rig.link.send(TYPED), "send while welcomed")
        rig.stopWithin()
        Thread.sleep(SETTLE_MS)
        rig.revoke()
        rig.link.start()
        rig.waitForState(LinkState.REVOKED)
        val lines = rig.logLines.toList()
        val text = lines.joinToString("\n")
        assertTrue(lines.isNotEmpty(), "positive control: the capture sees lines")
        assertTrue("link: refused 403 marked" in lines, "positive control: $lines")
        assertFalse(rig.tls.token.value in text, "token in the log")
        val planted = listOf(Frames.PLANTED_TEXT, TYPED, "Authorization", "Bearer")
        planted.forEach { assertFalse(it in text, "planted: $it") }
        assertEquals(emptyList<String>(), lines.filterNot { GRAMMAR.matches(it) }, "lines outside the grammar")
    }

    private companion object {
        const val WAIT = 5L
        const val SETTLE_MS = 500L
        const val TYPED = "typed-planted-3f9a"
        val GRAMMAR = Regex("""(link: [a-z0-9 _.]+|revoke [a-z0-9 =_.]+)""")
    }
}
