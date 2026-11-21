// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.link

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Spec B-11 (3 s info reply wait), B-15 (RSSI with the keep-alive), B-18 (per-arm stamps), B-20 (hourly time sync). */
class LinkUpkeepTest {
    private var now = 0L
    private var wall = 1_731_000_000_000L
    private val pending = mutableListOf<Pair<Long, () -> Unit>>()
    private val asked = mutableListOf<String>()
    private val drops = mutableListOf<LinkDrop>()
    private val timer =
        LinkTimer { delayMs, run ->
            val entry = (now + delayMs) to run
            pending += entry
            val cancel: () -> Unit = { pending.remove(entry) }
            cancel
        }
    private val link = LinkSupervisor({ now }, timer, { drops += it }) {}

    init {
        link.upkeep.actions =
            object : LinkActions {
                override fun syncTime() {
                    asked += "sync"
                }

                override fun readRssi(left: Boolean) {
                    asked += if (left) "rssi L" else "rssi R"
                }

                override fun note(line: String) {
                    if (!line.startsWith("ev=")) asked += line // the supervisor's event lines are not the upkeep's
                }
            }
    }

    private fun advance(ms: Long) {
        now += ms
        val due = pending.filter { it.first <= now }
        pending.removeAll(due)
        due.forEach { it.second() }
    }

    @Test
    fun `a ready link syncs the time every hour, a drop stops it`() {
        link.connectStarted()
        link.authenticated()
        advance(LinkUpkeep.TIME_SYNC_MS - 1)
        assertEquals(emptyList<String>(), asked)
        advance(1)
        assertEquals(listOf("sync"), asked)
        advance(LinkUpkeep.TIME_SYNC_MS)
        assertEquals(listOf("sync", "sync"), asked)
        link.armDropped("LEFT", 8)
        advance(LinkUpkeep.TIME_SYNC_MS * 2)
        assertEquals(listOf("sync", "sync"), asked, "no time sync after a drop")
        assertEquals(3_600_000L, LinkUpkeep.TIME_SYNC_MS)
    }

    @Test
    fun `each keep-alive reads that arm's RSSI`() {
        link.connectStarted()
        link.authenticated()
        link.keepAliveSent(left = true)
        link.keepAliveSent(left = false)
        assertEquals(listOf("rssi L", "rssi R"), asked)
    }

    @Test
    fun `an info request unanswered in 3 s is logged once, an answered one is not`() {
        link.connectStarted()
        link.authenticated()
        link.line(LinkUpkeep.INFO_ASKED)
        advance(2_999)
        link.upkeep.infoReply()
        advance(10_000)
        assertTrue(LinkUpkeep.NO_INFO_REPLY !in asked, "an answered request was logged as unanswered")
        link.line(LinkUpkeep.INFO_ASKED)
        advance(LinkUpkeep.INFO_REPLY_WAIT_MS)
        assertEquals(1, asked.count { it == LinkUpkeep.NO_INFO_REPLY })
        advance(LinkUpkeep.INFO_REPLY_WAIT_MS * 3)
        assertEquals(1, asked.count { it == LinkUpkeep.NO_INFO_REPLY }, "told more than once")
        assertEquals(3_000L, LinkUpkeep.INFO_REPLY_WAIT_MS)
    }

    @Test
    fun `the drop record carries per-arm stamps, RSSI, write fails and firmware`() {
        val stamps = ArmStamps({ now }, { wall })
        assertNull(stamps.facts().lastTxLeft)
        now = 5_000
        wall += 5_000
        stamps.sent("LEFT", 0)
        stamps.sent("RIGHT", 133)
        now = 6_000
        wall += 1_000
        stamps.heard("RIGHT")
        stamps.rssi("LEFT", -60)
        assertTrue(stamps.firmwareLine("G2: Left firmware: 1.2.3"))
        assertTrue(stamps.firmwareLine("G2: Right firmware: 1.2.4"))
        val facts = stamps.facts()
        assertEquals(Stamp(1_731_000_005_000L, 5_000), facts.lastTxLeft)
        assertEquals(Stamp(1_731_000_006_000L, 6_000), facts.lastRxRight)
        assertNull(facts.lastRxLeft)
        assertEquals(1, facts.writeFail)
        assertEquals(-60, facts.rssiLeft)
        assertEquals("L1.2.3,R1.2.4", facts.firmware)
        assertEquals("1731000005000/5000", facts.lastTxLeft.toString())
    }

    @Test
    fun `a heartbeat reply updates last_rx in the drop record of the supervisor`() {
        link.connectStarted()
        link.authenticated()
        now = 61_000
        link.upkeep.stamps.heard("RIGHT")
        link.armDropped("RIGHT", 19)
        val arms = drops.single().arms
        assertEquals(61_000L, arms?.lastRxRight?.uptimeMs)
    }
}
