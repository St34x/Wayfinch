// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

import app.hudcompanion.g2driver.sgcs.DriverReaders.Touch
import app.hudcompanion.g2driver.sgcs.Frames.hex
import app.hudcompanion.g2driver.sgcs.Frames.hub
import app.hudcompanion.g2driver.sgcs.Frames.intField
import app.hudcompanion.g2driver.sgcs.Frames.packet
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * T1.424: a malformed glasses notification is dropped by the driver's own readers, never thrown out of the posted
 * notification handler (SEC-364 S1, frames E3). `ProtobufReader.readBytes` refuses a length that is negative or runs
 * past the end; `G2ReceiveManager.handlePacket` refuses a last packet shorter than its CRC trailer.
 */
class FrameBoundsTest {
    private val receiver = DriverReaders.newReceiver()

    @Test
    fun `E3 field-13 length varint 0xFFFFFFFF gives no exception and no event`() {
        val payload = hex("08 02 6A FF FF FF FF 0F")
        assertEquals(mapOf(1 to 2), DriverReaders.fields(payload))
        assertNull(DriverReaders.touch(payload))
        assertNull(DriverReaders.notify(receiver, packet(payload)))
    }

    @Test
    fun `a length that is negative or overflows past the end is refused`() {
        val lengths =
            mapOf(
                "-1 (32 bits)" to "FF FF FF FF 0F",
                "-1 (64 bits)" to "FF FF FF FF FF FF FF FF FF 01",
                "Int.MIN" to "80 80 80 80 08",
                "Int.MAX (offset + len overflows)" to "FF FF FF FF 07",
                "one past the end" to "04",
            )
        for ((name, length) in lengths) {
            assertNull(DriverReaders.readBytes(hex("$length 41 42 43")), name)
            assertNull(DriverReaders.fields(hex("6A $length 41 42 43"))[13], name)
        }
    }

    @Test
    fun `a length that fits is read, the bound is exact`() {
        assertArrayEquals(hex("41 42 43"), DriverReaders.readBytes(hex("03 41 42 43")))
        assertArrayEquals(ByteArray(0), DriverReaders.readBytes(hex("00")))
        assertNull(DriverReaders.readBytes(hex("04 41 42 43")))
    }

    @Test
    fun `E3 8-byte transport frame, payload length 0 or 1, gives no exception and no event`() {
        val receiver = DriverReaders.newReceiver()
        assertNull(DriverReaders.packet(receiver, hex("AA 21 01 00 01 01 E0 00")))
        assertNull(DriverReaders.packet(receiver, hex("AA 21 01 01 01 01 E0 00 08")))
        assertNull(DriverReaders.notify(receiver, hex("AA 21 01 01 01 01 E0 00 08")))
    }

    @Test
    fun `a short last packet after a first packet is dropped, the next message still decodes`() {
        val payload = hub(intField(1, 0) + intField(2, 1))
        for (shortLength in 0..1) {
            assertNull(DriverReaders.packet(receiver, packet(payload.copyOf(4), total = 2, serial = 1)))
            val last = hex("AA 21 01 0$shortLength 02 02 E0 00 08")
            assertNull(DriverReaders.packet(receiver, last), "length $shortLength")
        }
        // The next message has the next sync id (byte 2): upstream keeps an unfinished partial under its sync id.
        val next = packet(payload).also { it[2] = 0x02 }
        assertEquals(Touch(0, 1), DriverReaders.notify(receiver, next))
    }

    @Test
    fun `control - a well-formed touch notification gives its event`() {
        val result = DriverReaders.packet(receiver, packet(hex("08 02")))
        assertEquals(Frames.HUB.toByte(), result?.first)
        assertArrayEquals(hex("08 02"), result?.second as ByteArray)
        assertEquals(Touch(0, 2), DriverReaders.notify(receiver, packet(hub(intField(1, 0) + intField(2, 2)))))
        assertArrayEquals(ByteArray(0), DriverReaders.packet(receiver, packet(ByteArray(0)))?.second as ByteArray)
    }
}
