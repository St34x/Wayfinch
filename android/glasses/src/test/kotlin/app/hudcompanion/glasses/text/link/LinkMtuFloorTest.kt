// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.link

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Spec B-07 (MTU per arm, < 247 fails the attempt as `mtu_low`, a late callback of a closed client ignored), B-03. */
class LinkMtuFloorTest {
    private val now = 0L
    private val drops = mutableListOf<LinkDrop>()
    private val verdicts = mutableListOf<LinkVerdict>()
    private val timer = LinkTimer { _, _ -> {} }
    private val link = LinkSupervisor({ now }, timer, { drops += it }) { verdicts += it }

    @Test
    fun `an MTU under 247 fails the attempt with reason mtu_low and the arm`() {
        link.connectStarted()
        link.line("G2: Connected to RIGHT: x")
        link.line("G2: onMtuChanged RIGHT mtu=185 status=0")
        assertEquals(listOf<LinkVerdict>(LinkVerdict.MtuLow), verdicts)
        val drop = drops.single()
        assertEquals("RIGHT", drop.arm)
        assertEquals("mtu_low", drop.reason)
        assertEquals("mtu_low", drop.endedBy)
        assertEquals(185, drop.mtuRight)
        assertEquals(LinkDrop.US, drop.closedBy)
    }

    @Test
    fun `247 is the floor itself and passes, each arm keeps its own value`() {
        link.connectStarted()
        link.line("G2: onMtuChanged LEFT mtu=247 status=0")
        link.line("G2: onMtuChanged RIGHT mtu=512 status=0")
        assertTrue(verdicts.isEmpty())
        link.armDropped("LEFT", 8)
        assertEquals(247, drops.single().mtuLeft)
        assertEquals(512, drops.single().mtuRight)
    }

    @Test
    fun `a late MTU callback of a closed client changes nothing`() {
        link.connectStarted()
        link.line("G2: onMtuChanged LEFT mtu=512 status=0")
        link.down()
        link.line("G2: onMtuChanged LEFT mtu=23 status=0")
        assertTrue(verdicts.isEmpty(), "a late low MTU must not fail anything")
        assertTrue(drops.isEmpty())
        link.connectStarted()
        link.armDropped("LEFT", 8)
        assertEquals(512, drops.single().mtuLeft, "the late value was not stored")
    }

    @Test
    fun `no bonded pair gives the pair-first hint`() {
        assertNull(link.hint.value)
        link.notBonded()
        assertEquals(LinkHint.PAIR_FIRST, link.hint.value)
        link.authenticated()
        assertNull(link.hint.value)
    }
}
