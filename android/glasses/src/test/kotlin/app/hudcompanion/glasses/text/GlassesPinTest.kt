// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.text.pin.ArmPair
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.386a: the read-only "is a pin stored" answer behind Settings > Glasses and Home. */
class GlassesPinTest {
    /** An address built at run time (no literal address in the test source). */
    private fun address(last: Int) = List(6) { if (it == 5) last.toString(16).uppercase() else "E2" }.joinToString(":")

    private val pair = ArmPair(address(0x41), address(0x42))

    @Test
    fun `an empty store holds no pin`() {
        assertFalse(GlassesPin.isStored(MemoryPins()))
    }

    @Test
    fun `a stored pair is a pin`() {
        assertTrue(GlassesPin.isStored(MemoryPins(pair)))
    }

    @Test
    fun `an unreadable store counts as stored so Forget stays reachable`() {
        val pins = MemoryPins(pair).also { it.broken = true }
        assertTrue(GlassesPin.isStored(pins))
        val empty = MemoryPins().also { it.broken = true }
        assertTrue(GlassesPin.isStored(empty), "unreadable never reads as no pin")
    }

    @Test
    fun `the answer follows a clear and never changes the store`() {
        val pins = MemoryPins(pair)
        assertTrue(GlassesPin.isStored(pins))
        assertEquals(0, pins.writes, "reading wrote nothing")
        assertTrue(pins.clear())
        assertFalse(GlassesPin.isStored(pins))
        assertEquals(0, pins.writes, "reading wrote nothing")
    }
}
