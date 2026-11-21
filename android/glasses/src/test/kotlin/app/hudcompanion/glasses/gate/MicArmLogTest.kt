// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.458, T1.461: the mic counts per arm every packet the driver read, with the drop reason, the driver's duplicates
 * and the raw trailer counters, one line per 50 packets.
 */
class MicArmLogTest {
    private val lines = mutableListOf<String>()

    @Test
    fun `each arm gets a line at its first packet and every 50th, with reasons and duplicates`() {
        var owned = true
        val tap = MicTap({ lines += it }) { owned }
        tap.packet(ByteArray(200), "L") // nobody collects
        assertEquals(
            listOf(
                "audio: arm=L packets=1 accepted=0 dropped=1 no_collector=1 size=0 not_owner=0 closed=0 other_arm=0 " +
                    "dup=0 counter=-1 missed=0",
            ),
            lines,
        )
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch { tap.packets().collect { } }
        repeat(46) { tap.packet(ByteArray(200), "L") }
        tap.packet(ByteArray(0), "L") // a size no mic packet has
        tap.duplicate("L")
        owned = false
        tap.packet(ByteArray(200), "L") // the 50th: hooks not owned
        assertEquals(2, lines.size, "$lines")
        val expected =
            "audio: arm=L packets=50 accepted=46 dropped=3 no_collector=1 size=1 not_owner=1 closed=0 other_arm=0 " +
                "dup=1 counter=-1 missed=0"
        assertEquals(expected, lines[1])
        owned = true
        tap.packet(ByteArray(200), "R")
        assertTrue(lines[2].startsWith("audio: arm=R packets=1 accepted=0 dropped=1 "), lines[2])
        assertTrue(" other_arm=1 " in lines[2], "the left arm is the source: the right packet is the other arm's")
        assertEquals(46L, tap.accepted)
        assertEquals(4L, tap.dropped)
        scope.cancel()
    }

    @Test
    fun `the raw counters of an arm are read before the duplicate check, with the counters it skipped`() {
        val tap = MicTap({ lines += it }) { true }
        for (counter in listOf(254, 255, 0, 3)) tap.raw("R", counter) // 255 -> 0 wraps, 0 -> 3 skips 1 and 2
        tap.raw("R", 3)
        tap.duplicate("R") // the driver dropped the repeat of 3: still one line, counted
        assertEquals(1, lines.size)
        assertTrue(lines.single().endsWith(" dup=1 counter=3 missed=2"), lines.single())
        tap.raw("R", 200) // a gap of 197: a late copy, not 196 lost packets
        repeat(49) { tap.duplicate("R") }
        assertTrue(lines.last().endsWith(" dup=50 counter=200 missed=2"), lines.last())
        assertTrue(lines.last().startsWith("audio: arm=R packets=50 "), lines.last())
    }

    @Test
    fun `a packet with no arm counts under the unknown arm and no line holds audio bytes`() {
        val tap = MicTap({ lines += it }) { true }
        tap.packet(ByteArray(200) { 0x41 })
        assertEquals(1, lines.size)
        assertTrue(lines.single().startsWith("audio: arm=? packets=1 "), lines.single())
        assertTrue("AAAA" !in lines.single() && "4141" !in lines.single(), lines.single())
    }
}
