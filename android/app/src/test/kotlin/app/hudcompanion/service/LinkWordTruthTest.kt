// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.375 (rule L6, UX-LINK-44): Home never says "reconnecting" unless a started link retries by itself. A link that
 * was never started (its service does not run) is "stopped"; a refused plan is "down".
 */
class LinkWordTruthTest {
    @Test
    fun `the wish on and no running service reads stopped in every state but revoked, never reconnecting`() {
        LinkState.entries.filter { it != LinkState.REVOKED }.forEach { state ->
            val word = linkWord(wanted = true, available = true, status = LinkStatus(state))
            assertEquals(LinkWord.STOPPED, word, "$state with no service")
        }
        assertEquals(LinkWord.STOPPED, linkWord(true, true, LinkStatus()), "the status of a link never started")
    }

    @Test
    fun `a refused plan reads down, never reconnecting, also while the next wait is armed`() {
        RefuseReason.entries.forEach { reason ->
            val refused = LinkStatus(refused = reason, started = true)
            assertEquals(LinkWord.DOWN, linkWord(wanted = true, available = true, status = refused), "$reason")
        }
    }

    @Test
    fun `reconnecting needs a started link in a state that retries by itself`() {
        val retrying = listOf(LinkState.NO_CONNECTION, LinkState.ACCESS_DENIED)
        LinkState.entries.forEach { state ->
            val word = linkWord(wanted = true, available = true, status = LinkStatus(state, started = true))
            val expected = if (state in retrying) LinkWord.RECONNECTING else LinkWord.DOWN
            assertEquals(expected, word, "$state started")
        }
    }

    @Test
    fun `off, no link, a fault and revoked win over stopped`() {
        assertEquals(LinkWord.OFF, linkWord(wanted = false, available = true, status = LinkStatus()))
        assertEquals(LinkWord.DOWN, linkWord(wanted = true, available = false, status = LinkStatus()))
        val fault = LinkStatus(fault = LinkFault.FLAG_UNREADABLE)
        assertEquals(LinkWord.DOWN, linkWord(wanted = true, available = true, status = fault))
        assertEquals(LinkWord.DOWN, linkWord(wanted = true, available = true, status = LinkStatus(LinkState.REVOKED)))
        assertEquals(LinkWord.UP, linkWord(true, true, LinkStatus(connected = true, started = true)))
    }

    @Test
    fun `the stopped word is its own resource and differs from reconnecting`() {
        val strings = File(androidRoot, "app/src/debug/res/values/strings_link.xml").readText()

        fun value(key: String) =
            checkNotNull(Regex("""<string name="$key">([^<]*)</string>""").find(strings)) { "no string $key" }
                .groupValues[1]
        assertEquals("Link: stopped", value("app_link_status_not_running"))
        assertNotEquals(value("app_link_status_reconnecting"), value("app_link_status_not_running"))
    }
}
