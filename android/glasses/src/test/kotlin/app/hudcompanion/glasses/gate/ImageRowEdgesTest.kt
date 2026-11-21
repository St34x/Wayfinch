// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The image upload row `0xE0:3` from the outside: expected rows are written out here, not read from the guard's
 * tables, and the frames probe the row's edges (encodings of the command, trailing fields, huge declared lengths,
 * oversize and empty payloads).
 */
class ImageRowEdgesTest {
    private val guard = FrameGuard()

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun verdict(
        service: Int,
        payload: ByteArray,
    ): Boolean = guard.decide(service, payload).allowed

    /** Command 3 and a length-delimited field 5 holding [inner], as the driver lays out an image fragment. */
    private fun upload(inner: ByteArray): ByteArray =
        bytes(0x08, 0x03, 0x10, 0x05, 0x2A, inner.size and 0x7F or 0x80, inner.size ushr 7) + inner

    @Test
    fun `the tables are exactly the written-out rows, so a widened or moved row fails here`() {
        assertEquals(
            mapOf(
                0x80 to setOf(4, 5, 128, 14),
                0x09 to setOf(1, 2),
                0xE0 to setOf(0, 3, 5, 7, 9, 12, 15),
                0x07 to setOf(1, 2, 3, 4, 5, 7, 9),
                0x01 to setOf(2, 4),
                0x0C to setOf(2),
                0x1F to setOf(0),
            ),
            FrameGuard.ALLOWED,
        )
        assertEquals(
            mapOf(
                0x80 to setOf(6),
                0xE0 to setOf(19),
                0x10 to setOf(1),
                0x0D to setOf(0),
                0x07 to setOf(6, 10),
            ),
            FrameGuard.DENIED_COMMANDS,
        )
        assertEquals(setOf(0x03, 0x08, 0x81), FrameGuard.DENIED_SERVICES)
    }

    @Test
    fun `no hub command other than the listed ones passes, whatever the encoding width`() {
        val allowed = setOf(0, 3, 5, 7, 9, 12) // the mic row 15 needs its payload: the command alone is denied
        for (command in 0..70_000) {
            assertEquals(command in allowed, verdict(0xE0, bytes(0x08) + varint(command)), "cmd=$command")
        }
    }

    private fun varint(value: Int): ByteArray {
        val out = ArrayList<Byte>()
        var rest = value
        while (rest >= 0x80) {
            out.add(((rest and 0x7F) or 0x80).toByte())
            rest = rest ushr 7
        }
        out.add(rest.toByte())
        return out.toByteArray()
    }

    @Test
    fun `command 3 written as a longer varint still reads as 3 and a value that only wraps to 3 does not`() {
        assertTrue(verdict(0xE0, bytes(0x08, 0x83, 0x00)))
        assertTrue(verdict(0xE0, bytes(0x08, 0x83, 0x80, 0x00)))
        assertTrue(verdict(0xE0, bytes(0x08, 0x83, 0x80, 0x80, 0x80, 0x00)))
        // 2^31 + 3 and 2^32 + 3: the low 32 bits are 3, the value is not an Int command
        assertFalse(verdict(0xE0, bytes(0x08, 0x83, 0x80, 0x80, 0x80, 0x08)))
        assertFalse(verdict(0xE0, bytes(0x08, 0x83, 0x80, 0x80, 0x80, 0x10)))
        assertFalse(verdict(0xE0, bytes(0x08, 0x83, 0x80, 0x80, 0x80, 0x80, 0x01))) // six bytes: 2^35 + 3
        assertEquals("DENY svc=0xE0 cmd=-1 bytes=6", guard.decide(0xE0, bytes(0x08, 0x83, 0x80, 0x80, 0x80, 0x10)).line)
    }

    @Test
    fun `the image row is the hub row only, on every other service id it is denied`() {
        for (service in -2..300) {
            if (service == 0xE0) continue
            assertFalse(verdict(service, bytes(0x08, 0x03)), "svc=$service")
        }
        assertTrue(verdict(0xE0, bytes(0x08, 0x03)))
    }

    @Test
    fun `a field 1 inside the fragment message does not change the command read from the top level`() {
        val deceptive = bytes(0x08, 0x0F, 0x08, 0x0F, 0x30, 0x00)
        assertTrue(verdict(0xE0, upload(deceptive)), "nested 08 0F is inside field 5")
        val audio = bytes(0x08, 0x0F, 0x2A, 0x02, 0x08, 0x03)
        assertFalse(verdict(0xE0, audio), "a nested 08 03 does not make command 15 an image upload")
        assertEquals("DENY svc=0xE0 cmd=15 bytes=${audio.size}", guard.decide(0xE0, audio).line)
    }

    @Test
    fun `a second top-level field 1 after a long fragment denies the frame, in both orders`() {
        val inner = ByteArray(4096) { 0x08 } // every byte looks like a field 1 tag
        val ok = upload(inner)
        assertTrue(verdict(0xE0, ok))
        assertFalse(verdict(0xE0, ok + bytes(0x08, 0x0F)))
        assertFalse(verdict(0xE0, ok + bytes(0x08, 0x03)))
        assertFalse(verdict(0xE0, bytes(0x08, 0x0F) + ok))
        assertFalse(verdict(0xE0, ok + bytes(0x0A, 0x00))) // field 1 again as length-delimited
    }

    @Test
    fun `a declared length beyond the frame or beyond an Int denies, it does not wrap`() {
        val tail = bytes(0x08, 0x03, 0x2A)
        assertFalse(verdict(0xE0, tail + bytes(0xFF, 0xFF, 0xFF, 0xFF, 0x0F) + ByteArray(8)))
        assertFalse(verdict(0xE0, tail + bytes(0x80, 0x80, 0x80, 0x80, 0x08) + ByteArray(8))) // 2^31
        assertFalse(verdict(0xE0, tail + bytes(0x80, 0x80, 0x80, 0x80, 0x10) + ByteArray(8))) // 2^32
        assertFalse(verdict(0xE0, tail + bytes(0x09) + ByteArray(8))) // one byte short
        assertTrue(verdict(0xE0, tail + bytes(0x08) + ByteArray(8))) // exact fit
        assertFalse(verdict(0xE0, tail + bytes(0x80))) // truncated length varint
    }

    @Test
    fun `zero-length and tag-only hub frames are denied with cmd -1`() {
        for (payload in listOf(ByteArray(0), bytes(0x08), bytes(0x08, 0x83), bytes(0x03), bytes(0x00))) {
            val decision = guard.decide(0xE0, payload)
            assertFalse(decision.allowed, payload.toList().toString())
            assertEquals("DENY svc=0xE0 cmd=-1 bytes=${payload.size}", decision.line)
        }
        assertEquals("ALLOW svc=0xE0 cmd=3 bytes=2", guard.decide(0xE0, bytes(0x08, 0x03)).line)
    }

    @Test
    fun `an oversize image frame is decided on its command alone and counted whole`() {
        // The gate has no size limit by design (a shape check for the row is backlog): this pins what it does today.
        val big = bytes(0x08, 0x03, 0x2A, 0x80, 0x80, 0x40) + ByteArray(1 shl 20) // field 5, length 2^20
        val decision = guard.decide(0xE0, big)
        assertTrue(decision.allowed, decision.line)
        assertEquals("ALLOW svc=0xE0 cmd=3 bytes=${big.size}", decision.line)
        assertFalse(verdict(0xE0, big.copyOf(big.size - 1)), "one byte short of the declared length")
    }

    @Test
    fun `two guards decide alike, and the decision does not depend on earlier frames`() {
        val first = FrameGuard()
        val second = FrameGuard()
        val image = upload(ByteArray(64))
        val audio = bytes(0x08, 0x0F)
        repeat(50) {
            assertFalse(first.decide(0xE0, audio).allowed)
            assertTrue(first.decide(0xE0, image).allowed)
            assertFalse(second.decide(0xE0, audio).allowed)
            assertFalse(first.decide(0xE0, audio).allowed)
        }
        assertTrue(second.decide(0xE0, image).allowed)
    }
}
