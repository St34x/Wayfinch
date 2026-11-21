// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** Rows the guard denies by name, empty and odd inputs, and the exact shape of the decision line. */
class FrameGuardRowsTest {
    private val guard = FrameGuard()
    private val lineShape = Regex("^(ALLOW|DENY) svc=0x[0-9A-F]{2} cmd=-?[0-9]+ bytes=[0-9]+$")

    private fun hex(value: Int) = Integer.toHexString(value).uppercase().padStart(2, '0')

    private fun frame(
        command: Int,
        vararg tail: Int,
    ): ByteArray = byteArrayOf(0x08, command.toByte()) + ByteArray(tail.size) { tail[it].toByte() }

    @Test
    fun `each denied row stays denied with trailing fields and prints its own command`() {
        val rows = listOf(0x10 to 1, 0x0D to 0, 0x0C to 2, 0x01 to 2, 0x80 to 6, 0x09 to 1, 0xE0 to 15, 0xE0 to 19)
        val tails =
            listOf(
                intArrayOf(),
                intArrayOf(0x12, 0x02, 0xAA, 0xBB), // a length-delimited field
                intArrayOf(0x10, 0x01), // a varint field
                intArrayOf(0x1D, 1, 2, 3, 4), // a fixed32 field
            )
        for ((service, command) in rows) {
            for (tail in tails) {
                val payload = frame(command, *tail)
                val decision = guard.decide(service, payload)
                assertFalse(decision.allowed, "svc=$service cmd=$command tail=${tail.size}")
                assertEquals("DENY svc=0x${hex(service)} cmd=$command bytes=${payload.size}", decision.line)
            }
        }
    }

    @Test
    fun `an allowed row with extra top-level fields is allowed and the line counts every byte`() {
        val payload = frame(4, 0x12, 0x02, 0xAA, 0xBB)
        val decision = guard.decide(0x80, payload)
        assertTrue(decision.allowed)
        assertEquals("ALLOW svc=0x80 cmd=4 bytes=6", decision.line)
    }

    /** An image upload as the driver lays it out: command 3, then the fragment message as length-delimited field 5. */
    private fun imageFragment(data: ByteArray): ByteArray {
        val inner = byteArrayOf(0x08, 0x0A, 0x30, 0x00, 0x42) + varint(data.size) + data // container 10, fragment 0
        return byteArrayOf(0x08, 0x03, 0x10, 0x05, 0x2A) + varint(inner.size) + inner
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
    fun `a full 4096-byte image fragment is allowed and its line holds no pixel byte in any form`() {
        val marker = ByteArray(16) { (0x5A xor (it * 37)).toByte() } // built at run time, not a literal of the code
        val data = ByteArray(4096) { (it * 13).toByte() }
        marker.copyInto(data, 1000)
        val payload = imageFragment(data)
        val decision = guard.decide(0xE0, payload)
        assertTrue(decision.allowed, decision.line)
        assertEquals("ALLOW svc=0xE0 cmd=3 bytes=${payload.size}", decision.line)
        assertTrue(lineShape.matches(decision.line), decision.line)
        val line = decision.line.uppercase()
        assertFalse(line.contains(marker.joinToString("") { hex(it.toInt() and 0xFF) }), line)
        assertFalse(line.contains(marker.joinToString(" ") { hex(it.toInt() and 0xFF) }), line)
        assertFalse(decision.line.contains(marker.joinToString(" ")), line) // decimal, signed
        assertFalse(decision.line.contains(marker.joinToString(" ") { (it.toInt() and 0xFF).toString() }), line)
        assertFalse(decision.line.contains(String(marker, Charsets.ISO_8859_1)), line)
    }

    @Test
    fun `the image row passes the strict field-1 walk only when well formed`() {
        val good = imageFragment(ByteArray(118) { it.toByte() })
        assertTrue(guard.decide(0xE0, good).allowed)
        val truncated = good.copyOf(good.size - 1) // field 5 declares one byte more than the frame holds
        assertFalse(guard.decide(0xE0, truncated).allowed)
        assertEquals("DENY svc=0xE0 cmd=-1 bytes=${truncated.size}", guard.decide(0xE0, truncated).line)
        val second = byteArrayOf(0x08, 0x03, 0x08, 0x0F) + good.copyOfRange(2, good.size) // field 1 again: 15 wins
        assertFalse(guard.decide(0xE0, second).allowed)
        for (service in listOf(0x80, 0x09, 0x01, 0x81, 0xC4)) {
            assertFalse(guard.decide(service, good).allowed, "the image row is a hub row only: svc=$service")
        }
    }

    @Test
    fun `an empty payload is denied on every service id with cmd -1 and bytes 0`() {
        for (service in 0..255) {
            val decision = guard.decide(service, ByteArray(0))
            assertFalse(decision.allowed, "svc=$service")
            assertEquals("DENY svc=0x${hex(service)} cmd=-1 bytes=0", decision.line)
        }
    }

    @Test
    fun `a service id outside 0 to 255 prints as two hex digits and is denied`() {
        for (service in listOf(-1, 256, 0x180, Int.MIN_VALUE, Int.MAX_VALUE)) {
            val decision = guard.decide(service, frame(4))
            assertFalse(decision.allowed, "svc=$service")
            assertTrue(lineShape.matches(decision.line), decision.line)
        }
    }

    @Test
    fun `the decision line is fully determined by verdict, service, command and size - for any payload`() {
        val random = Random(0x5EED)
        repeat(5000) {
            val size = random.nextInt(0, 65)
            val payload = ByteArray(size).also { random.nextBytes(it) }
            if (size > 0 && random.nextBoolean()) payload[0] = 0x08
            val service = random.nextInt(-3, 300)
            val decision = guard.decide(service, payload)
            val verdict = if (decision.allowed) "ALLOW" else "DENY"
            val cmd = if (service in 0..0xFF) FieldOne.command(payload) else -1
            val expected = "$verdict svc=0x${hex(service and 0xFF)} cmd=$cmd bytes=$size"
            assertEquals(expected, decision.line)
            assertTrue(lineShape.matches(decision.line), decision.line)
            assertTrue(decision.line.length <= "ALLOW svc=0xFF cmd=${Int.MAX_VALUE} bytes=64".length)
        }
    }

    @Test
    fun `no payload byte reaches the line - text, marker and address bytes are absent in every form`() {
        val text = "Hello glasses"
        val marker = ByteArray(16) { (0xA0 + it).toByte() }
        val address = "C4:11:22:33:44:55"
        val payload = byteArrayOf(0x08, 0x05, 0x12, 0x1F) + text.toByteArray() + marker + address.toByteArray()
        for (service in listOf(0x80, 0xE0, 0x09, 0x10, 0x01, 0x42, 300)) {
            val line = guard.decide(service, payload).line
            assertFalse(line.contains(text) || line.contains(address), line)
            assertFalse(line.contains(payload.joinToString(" ") { hex(it.toInt() and 0xFF) }), line)
            assertFalse(line.contains(payload.joinToString("") { hex(it.toInt() and 0xFF) }), line)
            assertFalse(line.contains(payload.joinToString(" ")), line) // decimal, signed
            assertTrue(lineShape.matches(line), line)
        }
    }
}
