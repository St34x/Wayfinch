// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The file-service bytes (`0xC4` START / DATA / RESULT_CHECK, the `0xC5` data packet) against the worked example of
 * even-g2-protocol (fork ithinkthisiscool, MIT) `tests/test_g2_offline.py:103-120`: its notification JSON, CRC-32 check
 * values and frame bytes. The example is read in code (that library was not tried live,
 * `transport/file_service.py:1-3`).
 */
class FileServiceFramesTest {
    /** `test_g2_offline.py:103-105`, byte for byte. */
    private val json =
        (
            "{\"android_notification\":{\"msg_id\":1,\"action\":0,\"app_identifier\":\"com.even.sg\"," +
                "\"title\":\"Test\",\"subtitle\":\"\",\"message\":\"Hello\",\"time_s\":1790000000," +
                "\"date\":\"20260921T133320\",\"display_name\":\"Even Realities\"}}"
        ).toByteArray(Charsets.UTF_8)

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** One single-packet transport frame as `EvenBLETransport.buildPackets` writes it, with the driver's CRC-16. */
    private fun frame(
        sync: Int,
        service: Int,
        payload: ByteArray,
    ): ByteArray {
        val crc = g2Crc16(payload)
        val head = intArrayOf(0xAA, 0x21, sync, payload.size + 2, 1, 1, service, 0x00)
        return head.map { it.toByte() }.toByteArray() + payload + byteArrayOf(crc.toByte(), (crc shr 8).toByte())
    }

    @Test
    fun `the CRC-32 of the file matches the check values (test_g2_offline py 108-110)`() {
        assertEquals(0xC052A8C8.toInt(), EvenFileService.crc32("123456789".toByteArray()))
        assertEquals(203, json.size)
        assertEquals(0xAC7F53F1.toInt(), EvenFileService.crc32(json))
    }

    @Test
    fun `START is 93 bytes, file type 1, the length, the CRC and the NUL-padded path (py 113-116)`() {
        val start =
            FileService.sendStart(
                FileService.TYPE_ANDROID_MSG_JSON_NOTIFICATION,
                json.size,
                EvenFileService.crc32(json),
                FileService.PATH_NOTIFY,
            )
        assertEquals(93, start.size)
        assertEquals(0, start[0].toInt())
        val path = "user/notify_whitelist.json".toByteArray(Charsets.US_ASCII)
        assertArrayEquals(path, start.copyOfRange(13, 13 + path.size))
        assertArrayEquals(ByteArray(54), start.copyOfRange(13 + path.size, 93))
        val wire = frame(0x10, 0xC4, start)
        assertEquals("aa21105f0101c4000001000000cb000000f1537f", hex(wire.copyOfRange(0, 20)))
        assertEquals("1b0d", hex(wire.copyOfRange(wire.size - 2, wire.size)))
        assertEquals(103, wire.size)
    }

    @Test
    fun `DATA and RESULT_CHECK are one byte each (py 117 and 120)`() {
        assertArrayEquals(byteArrayOf(0x01), FileService.sendData())
        assertArrayEquals(byteArrayOf(0x02), FileService.resultCheck())
        assertEquals("aa2111030101c40001d1f1", hex(frame(0x11, 0xC4, FileService.sendData())))
        assertEquals("aa2112030101c40002b2c1", hex(frame(0x12, 0xC4, FileService.resultCheck())))
    }

    @Test
    fun `the file goes out raw on 0xC5 with the CRC-16 of the whole file (py 118-119)`() {
        val wire = frame(0x11, 0xC5, json)
        assertEquals("aa2111cd0101c500", hex(wire.copyOfRange(0, 8)))
        assertEquals("f322", hex(wire.copyOfRange(wire.size - 2, wire.size)))
    }

    @Test
    fun `an ack frame gives cid and status, a bad CRC or service gives nothing`() {
        val ack = byteArrayOf(0x00, 0x05)
        val crc = g2Crc16(ack)
        val good =
            byteArrayOf(0xAA.toByte(), 0x12, 0x01, 0x04, 0x01, 0x01, 0xC4.toByte(), 0x00) + ack +
                byteArrayOf(crc.toByte(), (crc shr 8).toByte())
        assertArrayEquals(ack, EvenFileService.decodeAckFrame(good))
        assertNull(EvenFileService.decodeAckFrame(good.copyOf().also { it[10] = (it[10] + 1).toByte() }))
        assertNull(EvenFileService.decodeAckFrame(good.copyOf().also { it[6] = 0x04 }))
        assertEquals("NO_RESOURCES", FileService.statusName(5))
    }
}
