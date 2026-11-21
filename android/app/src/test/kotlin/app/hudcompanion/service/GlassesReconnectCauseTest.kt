// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

/** Spec B-31: `Reconnecting after <reason>, next try in N s` in the notification text, the reason a resource word. */
class GlassesReconnectCauseTest {
    private val strings = File(androidRoot, "app/src/main/res/values/strings_link.xml").readText()

    private fun resource(name: String) =
        Regex("""<string name="$name">([^<]*)</string>""")
            .find(strings)
            .let { checkNotNull(it) { "no string $name" } }
            .groupValues[1]

    private val formats =
        LinkFormats(
            BatteryFormats({ "G2: $it%" }, "G2: -", { "R1: $it%" }, "R1: -"),
            GlassesFormats(
                { it.name },
                { resource("app_link_glasses_reconnecting_in").replace("%1\$d", it.toString()) },
                { state, battery -> "$state $battery" },
                { cause, s ->
                    resource("app_link_glasses_reconnecting_after")
                        .replace("%1\$s", resource("app_link_glasses_cause_" + cause.name.lowercase()))
                        .replace("%2\$d", s.toString())
                },
            ),
        )

    private fun text(status: GlassesStatus) =
        linkText(formats, LinkBattery.Reading(g2 = null, r1 = null, connected = false, glasses = status))

    @Test
    fun `a retry after a signal loss says the cause and the wait`() {
        val status = withCause(glassesStatus(GlassesTextState.DISCONNECTED, null, false, 6_000L), DropCause.SIGNAL)
        assertEquals("Reconnecting after signal loss, next try in 6 s", text(status))
    }

    @Test
    fun `every cause has its own resource word`() {
        for (cause in DropCause.entries) {
            val status = withCause(glassesStatus(GlassesTextState.ERROR, null, false, 2_000L), cause)
            val word = resource("app_link_glasses_cause_" + cause.name.lowercase())
            assertEquals("Reconnecting after $word, next try in 2 s", text(status))
        }
    }

    @Test
    fun `no known cause keeps the short wait text`() {
        val status = glassesStatus(GlassesTextState.DISCONNECTED, null, false, 10_000L)
        assertEquals("Reconnecting in 10 s", text(status))
    }

    @Test
    fun `the drop record's ended_by maps to a cause, any other value to none`() {
        assertEquals(DropCause.SIGNAL, dropCause("radio"))
        assertEquals(DropCause.GLASSES, dropCause("firmware"))
        assertEquals(DropCause.NO_REPLY, dropCause("keepalive_miss"))
        assertEquals(DropCause.TIMEOUT, dropCause("step_timeout"))
        assertEquals(DropCause.SETUP, dropCause("mtu_low"))
        assertNull(dropCause("something else"))
        assertNull(dropCause(null))
    }

    @Test
    fun `waiting and connected never show a cause`() {
        val waiting = withCause(glassesStatus(GlassesTextState.DISCONNECTED, null, true, 6_000L), DropCause.SIGNAL)
        assertEquals(GlassesWord.WAITING, waiting.word)
        assertNull(waiting.after)
        assertNull(withCause(glassesStatus(GlassesTextState.CONNECTED, null, false, null), DropCause.SIGNAL).after)
    }
}
