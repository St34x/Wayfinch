// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.glasses.text.link.LinkHint
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

/** Spec B-22: the notification text is the glasses link state (state table, texts from the resource file). */
class GlassesStatusTest {
    private val strings = File(androidRoot, "app/src/main/res/values/strings_link.xml").readText()

    private fun resource(name: String) =
        Regex("""<string name="$name">([^<]*)</string>""")
            .find(strings)
            .let { checkNotNull(it) { "no string $name" } }
            .groupValues[1]
            .replace("%%", "%")

    /** The formats exactly as the resource file has them (placeholders filled the way `getString` does). */
    private val formats =
        LinkFormats(
            BatteryFormats(
                { resource("app_link_battery_g2").replace("%1\$d", it.toString()) },
                resource("app_link_battery_g2_unknown"),
                { resource("app_link_battery_r1").replace("%1\$d", it.toString()) },
                resource("app_link_battery_r1_unknown"),
            ),
            GlassesFormats(
                { resource("app_link_glasses_" + it.name.lowercase()) },
                { resource("app_link_glasses_reconnecting_in").replace("%1\$d", it.toString()) },
                { state, battery ->
                    resource("app_link_glasses_with_battery").replace("%1\$s", state).replace("%2\$s", battery)
                },
            ),
        )

    @Suppress("LongParameterList") // reason: a table helper over the five inputs of glassesStatus, all defaulted
    private fun status(
        state: GlassesTextState,
        hint: LinkHint? = null,
        waiting: Boolean = false,
        delay: Long? = null,
        attempt: Int = 0,
    ) = glassesStatus(state, hint, waiting, delay, attempt)

    private fun text(
        status: GlassesStatus?,
        g2: Int? = null,
    ) = linkText(formats, LinkBattery.Reading(g2 = g2, glasses = status))

    @Test
    fun `the state table of the glasses link`() {
        val table =
            listOf(
                status(GlassesTextState.CONNECTED) to GlassesStatus(GlassesWord.CONNECTED),
                status(GlassesTextState.CONNECTED, LinkHint.CLOSE_VENDOR_APP) to GlassesStatus(GlassesWord.CONNECTED),
                status(GlassesTextState.ERROR, LinkHint.CLOSE_VENDOR_APP, delay = 6_000) to
                    GlassesStatus(GlassesWord.CLOSE_VENDOR_APP),
                status(GlassesTextState.DISCONNECTED, LinkHint.PAIR_FIRST) to GlassesStatus(GlassesWord.PAIR_FIRST),
                status(GlassesTextState.DISCONNECTED, waiting = true, delay = 300_000) to
                    GlassesStatus(GlassesWord.WAITING),
                status(GlassesTextState.CONNECTING) to GlassesStatus(GlassesWord.CONNECTING),
                status(GlassesTextState.CONNECTING, attempt = 1) to GlassesStatus(GlassesWord.WAITING),
                status(GlassesTextState.CONNECTING, waiting = true) to GlassesStatus(GlassesWord.WAITING),
                status(GlassesTextState.CONNECTING, LinkHint.PAIR_FIRST, attempt = 3) to
                    GlassesStatus(GlassesWord.PAIR_FIRST),
                status(GlassesTextState.CONNECTED, attempt = 3) to GlassesStatus(GlassesWord.CONNECTED),
                status(
                    GlassesTextState.ERROR,
                    delay = 6_000,
                    attempt = 2,
                ) to GlassesStatus(GlassesWord.RECONNECTING, 6),
                status(GlassesTextState.DISCONNECTED, delay = 6_000) to GlassesStatus(GlassesWord.RECONNECTING, 6),
                status(GlassesTextState.ERROR, delay = 1_500) to GlassesStatus(GlassesWord.RECONNECTING, 2),
                status(GlassesTextState.DISCONNECTED) to GlassesStatus(GlassesWord.RECONNECTING),
            )
        table.forEachIndexed { i, (got, want) -> assertEquals(want, got, "row $i") }
    }

    @Test
    fun `only the first connect says Connecting, every retry after a failed attempt says Waiting for glasses`() {
        val rig = ReconnectRig(wished = true)
        val policy = rig.policy

        fun word(state: GlassesTextState) =
            glassesStatus(state, null, policy.waitingForGlasses, policy.nextDelayMs.value, policy.attemptNumber)

        policy.connectRequested() // the user's own Connect: the caller connects, the adapter says CONNECTING
        rig.state(GlassesTextState.CONNECTING)
        assertEquals(GlassesStatus(GlassesWord.CONNECTING), word(GlassesTextState.CONNECTING), "the first connect")
        rig.state(GlassesTextState.ERROR) // the glasses sit in the case: the attempt fails
        assertEquals(GlassesStatus(GlassesWord.RECONNECTING, 2), word(GlassesTextState.ERROR), "the wait")
        rig.timer.advance(2_000) // the retry
        rig.state(GlassesTextState.CONNECTING)
        assertEquals(GlassesStatus(GlassesWord.WAITING), word(GlassesTextState.CONNECTING), "the first retry")
        rig.state(GlassesTextState.ERROR)
        rig.timer.advance(6_000)
        rig.state(GlassesTextState.CONNECTING)
        assertEquals(GlassesStatus(GlassesWord.WAITING), word(GlassesTextState.CONNECTING), "the second retry")
        rig.state(GlassesTextState.CONNECTED) // the glasses came back
        assertEquals(GlassesStatus(GlassesWord.CONNECTED), word(GlassesTextState.CONNECTED), "reconnected")
    }

    @Test
    fun `a retry after a long link that dropped says Waiting for glasses, a fresh Connect says Connecting again`() {
        val rig = ReconnectRig(wished = true)
        val policy = rig.policy

        fun word(state: GlassesTextState) =
            glassesStatus(state, null, policy.waitingForGlasses, policy.nextDelayMs.value, policy.attemptNumber)

        policy.connectRequested()
        rig.state(GlassesTextState.CONNECTED)
        rig.timer.advance(60_000) // a link that held for over 30 s resets the ladder at its drop
        rig.state(GlassesTextState.DISCONNECTED)
        rig.timer.advance(2_000)
        rig.state(GlassesTextState.CONNECTING)
        assertEquals(GlassesStatus(GlassesWord.WAITING), word(GlassesTextState.CONNECTING), "the retry after the drop")
        rig.state(GlassesTextState.ERROR)
        policy.connectRequested() // the user taps Connect again: a fresh start
        rig.state(GlassesTextState.CONNECTING)
        assertEquals(GlassesStatus(GlassesWord.CONNECTING), word(GlassesTextState.CONNECTING), "his own Connect")
    }

    @Test
    fun `after ten minutes without the glasses the word stays Waiting for glasses whatever the state`() {
        val rig = ReconnectRig(wished = true)
        val policy = rig.policy
        policy.connectRequested()
        rig.state(GlassesTextState.ERROR)
        rig.timer.advance(GlassesBackoff.WAITING_AFTER_MS)
        assertEquals(true, policy.waitingForGlasses)
        listOf(GlassesTextState.CONNECTING, GlassesTextState.ERROR, GlassesTextState.DISCONNECTED).forEach {
            val got = glassesStatus(it, null, policy.waitingForGlasses, policy.nextDelayMs.value, policy.attemptNumber)
            assertEquals(GlassesStatus(GlassesWord.WAITING), got, "$it")
        }
        assertEquals(GlassesStatus(GlassesWord.WAITING), status(GlassesTextState.CONNECTING, waiting = true))
    }

    @Test
    fun `a pending background connect reads Waiting for glasses, his own direct Connect reads Connecting`() {
        val rig = ReconnectRig(wished = true)
        val policy = rig.policy
        policy.connectRequested()
        rig.state(GlassesTextState.CONNECTING) // the user's own direct connect
        assertEquals(false, policy.inBackground)
        val direct =
            glassesStatus(GlassesTextState.CONNECTING, null, policy.waitingForGlasses, null, policy.attemptNumber)
        assertEquals(GlassesStatus(GlassesWord.CONNECTING), direct)
        rig.state(GlassesTextState.ERROR)
        rig.timer.advance(GlassesBackoff.WAITING_AFTER_MS + 20_000) // ten minutes without the glasses: waiting mode
        rig.state(GlassesTextState.ERROR)
        rig.timer.advance(10_000) // the next attempt is a background connect with no time limit
        rig.state(GlassesTextState.CONNECTING)
        assertEquals(true, policy.inBackground)
        assertEquals(true, policy.waitingForGlasses, "the policy makes a background connect only while waiting")
        val pending = glassesStatus(GlassesTextState.CONNECTING, null, policy.waitingForGlasses, null, 0)
        assertEquals(GlassesStatus(GlassesWord.WAITING), pending, "waiting is checked before CONNECTING")
    }

    @Test
    fun `the notification texts of the spec`() {
        assertEquals("Connected · G2: 80%", text(GlassesStatus(GlassesWord.CONNECTED), g2 = 80))
        assertEquals("Reconnecting in 6 s", text(GlassesStatus(GlassesWord.RECONNECTING, 6), g2 = 80))
        assertEquals("Reconnecting", text(GlassesStatus(GlassesWord.RECONNECTING)))
        assertEquals("Waiting for glasses", text(GlassesStatus(GlassesWord.WAITING)))
        assertEquals("Close the Even app", text(GlassesStatus(GlassesWord.CLOSE_VENDOR_APP)))
        assertEquals("Pair the glasses first", text(GlassesStatus(GlassesWord.PAIR_FIRST)))
        assertEquals("Connecting", text(GlassesStatus(GlassesWord.CONNECTING)))
    }

    @Test
    fun `without the glasses wanted the text stays the battery text`() {
        assertEquals("G2: 80%", text(null, g2 = 80))
        val before = LinkBattery.Reading(connected = true, g2 = 80, glasses = GlassesStatus(GlassesWord.CONNECTED))
        val off = glassesReading(before, GlassesStatus(GlassesWord.RECONNECTING, 2), wanted = false)
        assertNull(off.glasses)
        assertEquals(false, off.connected)
        assertEquals(80, off.g2, "the battery level stays")
        val on = glassesReading(before, GlassesStatus(GlassesWord.RECONNECTING, 2), wanted = true)
        assertEquals(GlassesStatus(GlassesWord.RECONNECTING, 2), on.glasses)
        assertEquals(false, on.connected, "connected follows the glasses")
    }

    @Test
    fun `planted negatives a wrong word, a lost wait and a battery-only text are told apart`() {
        // each plant is what a broken mapping would produce; the oracle must reject it
        assertNotEquals(GlassesStatus(GlassesWord.RECONNECTING, 6), status(GlassesTextState.CONNECTED, delay = 6_000))
        assertNotEquals(GlassesStatus(GlassesWord.RECONNECTING), status(GlassesTextState.ERROR, delay = 6_000))
        assertNotEquals(text(null, g2 = 80), text(GlassesStatus(GlassesWord.CONNECTED), g2 = 80))
        assertNotEquals(
            text(GlassesStatus(GlassesWord.RECONNECTING)),
            text(GlassesStatus(GlassesWord.RECONNECTING, 6)),
        )
        // the limiter key: a link-state change differs, a battery change alone does not
        val up = LinkBattery.Reading(connected = true, g2 = 80, glasses = GlassesStatus(GlassesWord.CONNECTED))
        assertEquals(up.linkState, up.copy(g2 = 79).linkState)
        assertNotEquals(up.linkState, up.copy(glasses = GlassesStatus(GlassesWord.RECONNECTING, 2)).linkState)
    }
}
