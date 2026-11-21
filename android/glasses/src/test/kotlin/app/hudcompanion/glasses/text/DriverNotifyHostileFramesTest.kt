// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * The driver's posted notification body fed hostile glasses frames (zero, one, seven and eight byte frames, every
 * payload length, varint edge values, truncated and stale multi-packet sequences, maximum-length payloads): a
 * malformed notification is dropped, never thrown, and reaches no host listener event. The fuzz tests are in
 * [DriverNotifyHostileFramesFuzzTest]. Unlike the driver module's reader tests, the touch decision here is the
 * driver's own.
 */
class DriverNotifyHostileFramesTest : DriverNotifyTestBase() {
    @Test
    fun `control - a well-formed touch notification reaches the listener once`() {
        notifier.feed(Wire.packet(Wire.click()))
        Thread.sleep(SETTLE_MS)
        assertEquals(listOf("touch single_tap 2"), touches(), "all events: $events")
    }

    @Test
    fun `an EvenHub payload with a field-13 length varint 0xFFFFFFFF is dropped and the driver still works`() {
        val payload = Wire.hex("08 02 6A FF FF FF FF 0F")
        assertDropped(Wire.packet(payload), what = "no event for the E3 payload")
        notifier.feed(Wire.packet(Wire.click(), sync = 2))
        assertEquals(1, touches().size, "the next well-formed touch still gets through: $events")
    }

    @Test
    fun `a last packet whose payload length is 0 or 1 is dropped and the driver still works`() {
        assertDropped(
            Wire.hex("AA 21 01 00 01 01 E0 00"),
            Wire.hex("AA 21 01 01 01 01 E0 00 08"),
            Wire.hex("AA 21 01 01 01 01 E0 00 08").copyOf(8) + ByteArray(1),
            what = "no event for the 8-byte frames",
        )
        notifier.feed(Wire.packet(Wire.click(), sync = 2))
        assertEquals(1, touches().size, "the next well-formed touch still gets through: $events")
    }

    @Test
    fun `frames of zero, one, seven and eight bytes and every payload length byte are dropped`() {
        val frames = mutableListOf(ByteArray(0), byteArrayOf(0xAA.toByte()), Wire.hex("AA 21 01 00 01 01 E0"))
        for (length in 0..MAX_BYTE) {
            for ((total, serial) in listOf(1 to 1, 2 to 1, 2 to 2, 0 to 0, MAX_BYTE to MAX_BYTE, 3 to 2)) {
                val header = byteArrayOf(0xAA.toByte(), 0x21, 0x01, length.toByte(), total.toByte(), serial.toByte())
                frames += header + Wire.HUB.toByte() + 0.toByte()
            }
        }
        assertDropped(*frames.toTypedArray(), what = "no event for a header without its payload")
    }

    @Test
    fun `varint edge values as a length of field 13 or of a nested field are dropped`() {
        val lengths =
            listOf(
                "FF FF FF FF 0F", // 0xFFFFFFFF
                "80 80 80 80 08", // Int.MIN_VALUE
                "FF FF FF FF 07", // Int.MAX_VALUE
                "FE FF FF FF 07", // Int.MAX_VALUE - 1
                "FF FF FF FF FF FF FF FF FF 01", // -1 as 64 bits
                "80 80 80 80 80 80 80 80 80 01", // 2^63
                "FF FF FF FF FF FF FF FF FF FF 01", // 11 bytes, still continuing: not a varint
                "80 80 80 80 10 41 42 43", // 2^32 narrows to 0
                "83 80 80 80 10 41 42 43", // 2^32 + 3 narrows to 3
                "FF 7F", // 16383
                "80 01", // 128
                "7F",
            )
        for (length in lengths) {
            val tail = Wire.hex("41 42 43")
            assertDropped(
                Wire.packet(Wire.hex("08 02 6A $length") + tail),
                Wire.packet(Wire.hex("08 02") + Wire.lenField(13, Wire.hex("1A $length") + tail)),
                Wire.packet(Wire.hex("08 02") + Wire.lenField(13, Wire.lenField(3, Wire.hex("1A $length") + tail))),
                what = "length $length",
            )
        }
    }

    @Test
    fun `payloads of the maximum length, single and in 255 packets, are handled without an exception`() {
        val rnd = Random(MAX_SEED)
        val big = rnd.nextBytes(MAX_BYTE - 2)
        assertEquals(big.size, (notifier.packet(Wire.packet(big, service = 0x7E))?.second as ByteArray).size)
        notifier.feed(Wire.packet(big))
        val chunks = Wire.message(rnd.nextBytes(MAX_BYTE * 100), 100, service = 0x7E, sync = 4)
        assertEquals(MAX_BYTE, chunks.size)
        val results = chunks.map { notifier.packet(it) }
        assertTrue(results.dropLast(1).all { it == null })
        assertEquals(MAX_BYTE * 100, (results.last()?.second as ByteArray).size)
    }

    @Test
    fun `a truncated or reordered multi-packet sequence is dropped and the next message decodes`() {
        val payload = Wire.click()
        val parts = Wire.message(payload, chunk = 4, sync = 7)
        assertTrue(parts.size >= 3)
        // The second packet without its first, the first and the last without the middle, the first alone.
        assertNull(notifier.packet(parts[1]))
        assertNull(notifier.packet(parts.first()))
        assertNull(notifier.packet(parts.last().copyOf(8)))
        assertDropped(parts[1], parts.last().copyOf(8), what = "truncated sequences give no event")
        // A complete message with another sync id still decodes after the broken ones.
        for (part in Wire.message(payload, chunk = 4, sync = 8)) notifier.feed(part)
        assertEquals(1, touches().size, "a complete sequence gives its one event: $events")
    }

    @Test
    fun `a last packet of payload length 2 is an empty payload, not a dropped frame`() {
        val result = notifier.packet(Wire.packet(ByteArray(0)))
        assertNotNull(result)
        assertEquals(0, (result?.second as ByteArray).size)
    }

    @Test
    fun `known gap - the partial of a message that never finished answers the next message with its sync id`() {
        val first = Wire.message(Wire.click(), chunk = 4, sync = 9)
        assertNull(notifier.packet(first.first()))
        // The last packet is lost or dropped. The next, single-packet message with sync id 9 is another payload.
        val other = Wire.hex("08 01 10 02")
        val result = notifier.packet(Wire.packet(other, sync = 9))
        assertNotNull(result)
        val got = result?.second as ByteArray
        assertArrayEquals(Wire.click().copyOf(4), got, "the stale partial, not the new payload")
        // The partial is consumed by that answer: the same message again arrives as itself.
        assertArrayEquals(other, notifier.packet(Wire.packet(other, sync = 9))?.second as ByteArray)
    }

    @Test
    fun `known gap - a short last packet leaves its partial that answers the next message with its sync id`() {
        val parts = Wire.message(Wire.click(), chunk = 4, sync = 10)
        val count = "%02X".format(parts.size)
        assertNull(notifier.packet(parts.first()))
        assertNull(notifier.packet(Wire.hex("AA 21 0A 01 $count $count E0 00 08")))
        val other = Wire.hex("08 01 10 02")
        assertArrayEquals(
            Wire.click().copyOf(4),
            notifier.packet(Wire.packet(other, sync = 10))?.second as ByteArray,
        )
    }

    @Test
    fun `known gap - middle packets of one sync id are appended without a bound`() {
        val middle = Wire.packet(ByteArray(MAX_BYTE - 2), total = 3, serial = 2, sync = 11)
        assertNull(notifier.packet(Wire.packet(ByteArray(1), total = 3, serial = 1, sync = 11)))
        repeat(GROWTH_PACKETS) { assertNull(notifier.packet(middle)) }
        val last = notifier.packet(Wire.packet(ByteArray(1), total = 3, serial = 3, sync = 11))?.second as ByteArray
        assertEquals(1 + GROWTH_PACKETS * (MAX_BYTE - 2) + 1, last.size)
    }

    private companion object {
        const val SETTLE_MS = 50L
        const val GROWTH_PACKETS = 1000
        const val MAX_SEED = 255
    }
}
