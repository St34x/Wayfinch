// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.content.Context
import app.hudcompanion.glasses.text.link.LinkSupervisor
import app.hudcompanion.glasses.text.log.MaskingLog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * T1.458: the link lines of the adapter's hooks: keep-alive and its echo per arm, an arm drop (the supervisor's
 * `keepalive` / `arm_drop` events, through its log note), a failed GATT write.
 */
class ForwardingHooksLinesTest {
    private val lines = mutableListOf<String>()
    private var owner = true
    private val link = LinkSupervisor({ 0L }, { _, _ -> {} }, {}) {}

    init {
        // the adapter's own note path (masked log), so the lines are the ones the glasses log gets
        link.upkeep.actions =
            DriverLinkActions({ error("no driver in a JVM test") }, { it.run() }, { false }, MaskingLog { lines += it })
    }

    private val hooks =
        object : ForwardingHooks() {
            override val context: Context get() = error("no context in a JVM test")
            override val supervisor: LinkSupervisor get() = link
            override val port: DriverEvents? get() = null

            override fun isOwner(): Boolean = owner

            override fun line(text: String) {
                lines += text
            }
        }

    @Test
    fun `keep-alive, echo, arm drop and a failed write each give one line with the arm`() {
        hooks.keepAliveSent(true)
        hooks.keepAliveSent(false)
        hooks.keepAliveEcho("L")
        hooks.frameOut("LEFT", 0) // a good write: no line
        hooks.frameAllowed(0x80, 14)
        hooks.frameOut("RIGHT", 133)
        hooks.armDropped("RIGHT", 8)
        assertEquals(
            listOf(
                "ev=keepalive dir=tx arm=L",
                "ev=keepalive dir=tx arm=R",
                "ev=keepalive dir=rx arm=L latency_ms=0 rssi=-",
                "link: write_fail arm=RIGHT status=133 last_allowed=0x80:14",
                "ev=arm_drop arm=RIGHT gatt_status=8",
            ),
            lines,
        )
    }

    @Test
    fun `an outgoing 0x07 frame gets one line with the arm and the GATT status of its write`() {
        hooks.frameAllowed(0x07, 1) // ENTER
        hooks.frameOut("RIGHT", 0)
        hooks.frameOut("RIGHT", 0) // a later write report is not the ENTER's: no second line
        hooks.frameAllowed(0x07, 9) // heartbeat
        hooks.frameOut("RIGHT", 133)
        hooks.frameAllowed(0x07, 7) // PROMPT, then another frame passes before its write reports
        hooks.frameAllowed(0x80, 14)
        hooks.frameOut("LEFT", 0)
        assertEquals(
            listOf(
                "nativeai: out cmd=1 arm=RIGHT status=0",
                "nativeai: out cmd=9 arm=RIGHT status=133",
                "link: write_fail arm=RIGHT status=133 last_allowed=0x07:9",
            ),
            lines,
        )
    }

    @Test
    fun `hooks that are no longer the adapter's write nothing`() {
        owner = false
        hooks.keepAliveSent(true)
        hooks.keepAliveEcho("R")
        hooks.frameOut("LEFT", 133)
        hooks.armDropped("LEFT", 8)
        assertEquals(emptyList<String>(), lines)
    }
}
