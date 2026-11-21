// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The notification control rows `0x04` cmd 1 / cmd 3 and the file command rows `0xC4` (START, DATA, RESULT_CHECK),
 * from reference bytes (local clones in `.local/refs/`, cited per case) and the vendored driver's builder shape.
 */
class NotifyRowTest {
    private val guard = FrameGuard()

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun allowed(
        service: Int,
        payload: ByteArray,
    ) = guard.decide(service, payload).allowed

    /** `{1: 1, 2: 0x2A, 3: sub}` around a CTRL sub-message of varint pairs (field, value), values below 128. */
    private fun ctrl(vararg sub: Int) = bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, sub.size) + bytes(*sub)

    /** The vendored driver's CTRL shape (`NotificationProto.notificationCtrl`, G2.kt): fields 1, 2, 3, 5 always. */
    private fun driverCtrl(
        enable: Int,
        auto: Int,
        time: Int,
        dnd: Int,
    ) = ctrl(0x08, enable, 0x10, auto, 0x18, time, 0x28, dnd)

    /** `{1: 3, 2: 0x2A, 6: sub}`: WHITELIST_CTRL around [sub]. */
    private fun whitelist(vararg sub: Int) = bytes(0x08, 0x03, 0x10, 0x2A, 0x32, sub.size) + bytes(*sub)

    private val path = "user/notify_whitelist.json".toByteArray(Charsets.US_ASCII)

    /** START: cid 0, file type, length, CRC (LE u32 each), then the 80-byte path field. */
    private fun start(
        type: Long,
        length: Long,
        name: ByteArray = path,
    ): ByteArray {
        val words = listOf(type, length, 0xAC7F53F1L).flatMap { w -> (0 until 4).map { (w shr (8 * it)) and 0xFF } }
        return bytes(0, *words.map { it.toInt() }.toIntArray()) + name.copyOf(80)
    }

    @Test
    fun `the reference CTRL builders' frame passes, the Even app's frame without field 5 is denied`() {
        // open-g2-hub lib/protocol/file_service.dart:131-136 and the protocol fork transport/file_service.py:152-162
        // with DND on: fields 1, 2, 3 then 5 = 1
        val dndOn = hex("080110331a080801100118052801")
        assertEquals("ALLOW svc=0x04 cmd=1 bytes=14", guard.decide(0x04, dndOn).line)
        // ithinkthisiscool-even-g2-protocol tests/test_g2_offline.py:154-155 ("matches app bytes"): DND off is left
        // out, so the sub-message lacks field 5; the row wants each of the four fields once (our driver sends all four)
        assertEquals("DENY svc=0x04 cmd=1 bytes=12", guard.decide(0x04, hex("080110331a06080110011805")).line)
    }

    @Test
    fun `the driver's CTRL shape passes for every allowed value and the three display times`() {
        val switches = listOf(0, 1)
        val shapes = switches.flatMap { e -> switches.flatMap { a -> switches.map { d -> Triple(e, a, d) } } }
        for ((enable, auto, dnd) in shapes) {
            for (time in listOf(3, 5, 10)) {
                assertTrue(allowed(0x04, driverCtrl(enable, auto, time, dnd)), "e=$enable a=$auto t=$time d=$dnd")
            }
        }
        // the sub-message fields in another order: protobuf reads them the same, the row names no order
        assertTrue(allowed(0x04, ctrl(0x28, 0x01, 0x18, 0x05, 0x10, 0x00, 0x08, 0x01)), "fields 5, 3, 2, 1")
    }

    @Test
    fun `a CTRL display time outside 3, 5 and 10 is denied`() {
        for (time in listOf(0, 1, 2, 4, 6, 9, 11, 30, 127)) {
            assertFalse(allowed(0x04, driverCtrl(1, 0, time, 1)), "display time $time")
        }
    }

    @Test
    fun `a CTRL switch value other than 0 or 1 is denied`() {
        assertFalse(allowed(0x04, driverCtrl(2, 0, 5, 1)), "enable 2")
        assertFalse(allowed(0x04, driverCtrl(1, 2, 5, 1)), "auto display 2")
        assertFalse(allowed(0x04, driverCtrl(1, 0, 5, 2)), "dnd 2")
    }

    @Test
    fun `a CTRL sub-message with a missing, extra or repeated field is denied`() {
        val bad =
            listOf(
                ctrl(0x10, 0x00, 0x18, 0x05, 0x28, 0x01), // no enable
                ctrl(0x08, 0x01, 0x18, 0x05, 0x28, 0x01), // no auto display
                ctrl(0x08, 0x01, 0x10, 0x00, 0x28, 0x01), // no display time
                ctrl(0x08, 0x01, 0x10, 0x00, 0x18, 0x05), // no dnd
                ctrl(0x08, 0x01, 0x10, 0x00, 0x18, 0x05, 0x20, 0x01, 0x28, 0x01), // field 4
                ctrl(0x08, 0x01, 0x10, 0x00, 0x18, 0x05, 0x28, 0x01, 0x30, 0x01), // field 6
                ctrl(0x08, 0x01, 0x10, 0x00, 0x18, 0x05, 0x28, 0x01, 0x28, 0x01), // field 5 twice
                ctrl(0x08, 0x01, 0x08, 0x01, 0x10, 0x00, 0x18, 0x05), // field 1 twice, no field 5
                ctrl(0x08, 0x01, 0x10, 0x00, 0x18, 0x05, 0x28, 0x01, 0x08, 0x00), // field 1 twice
                ctrl(0x08, 0x01, 0x10, 0x00, 0x1A, 0x01, 0x05, 0x28, 0x01), // display time as bytes
                ctrl(), // empty
            )
        for (payload in bad) assertFalse(allowed(0x04, payload), payload.toList().toString())
    }

    @Test
    fun `a CTRL frame that is not exactly command, magic and one sub-message is denied`() {
        val sub = bytes(0x08, 0x01, 0x10, 0x00, 0x18, 0x05, 0x28, 0x01)
        assertFalse(allowed(0x04, bytes(0x08, 0x01)), "the command alone")
        assertFalse(allowed(0x04, bytes(0x08, 0x01, 0x1A, 0x08) + sub), "no magic")
        assertFalse(allowed(0x04, bytes(0x08, 0x01, 0x12, 0x01, 0x2A, 0x1A, 0x08) + sub), "magic as bytes")
        assertFalse(allowed(0x04, bytes(0x08, 0x01, 0x10, 0x2A, 0x18, 0x08)), "sub-message as a varint")
        assertFalse(allowed(0x04, bytes(0x08, 0x01, 0x10, 0x2A, 0x22, 0x08) + sub), "sub-message as field 4")
        assertFalse(allowed(0x04, driverCtrl(1, 0, 5, 1) + bytes(0x20, 0x01)), "extra top field")
        assertFalse(allowed(0x04, bytes(0x10, 0x2A, 0x08, 0x01, 0x1A, 0x08) + sub), "magic first")
        assertFalse(allowed(0x04, bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x09) + sub), "length past the end")
    }

    @Test
    fun `the whitelist disable 1 frame passes, disable 0 and every other shape is denied`() {
        // open-g2-hub lib/protocol/file_service.dart:139-144 and the protocol fork transport/file_service.py:165-169
        assertEquals("ALLOW svc=0x04 cmd=3 bytes=8", guard.decide(0x04, whitelist(0x08, 0x01)).line)
        assertFalse(allowed(0x04, whitelist(0x08, 0x00)), "whitelist disable 0")
        assertFalse(allowed(0x04, whitelist(0x08, 0x02)), "disable 2")
        assertFalse(allowed(0x04, whitelist(0x08, 0x01, 0x10, 0x00)), "a second sub field")
        assertFalse(allowed(0x04, whitelist(0x08, 0x01, 0x08, 0x01)), "disable twice")
        assertFalse(allowed(0x04, whitelist(0x10, 0x01)), "field 2 in place of 1")
        assertFalse(allowed(0x04, whitelist()), "empty")
        assertFalse(allowed(0x04, bytes(0x08, 0x03, 0x10, 0x2A, 0x2A, 0x02, 0x08, 0x01)), "body as field 5")
        assertFalse(allowed(0x04, bytes(0x08, 0x03, 0x10, 0x2A, 0x1A, 0x02, 0x08, 0x01)), "body as field 3")
        assertFalse(allowed(0x04, bytes(0x08, 0x01, 0x10, 0x2A, 0x32, 0x02, 0x08, 0x01)), "cmd 1 with the cmd 3 body")
    }

    @Test
    fun `0x04 cmd 2 iOS, cmd 4 whitelist check and every other command are denied`() {
        val ctrlBody = bytes(0x10, 0x2A, 0x1A, 0x08, 0x08, 0x01, 0x10, 0x00, 0x18, 0x05, 0x28, 0x01)
        assertFalse(allowed(0x04, bytes(0x08, 0x02) + ctrlBody), "cmd 2 with a CTRL body")
        assertFalse(allowed(0x04, bytes(0x08, 0x04, 0x10, 0x2A, 0x32, 0x02, 0x08, 0x01)), "cmd 4 shaped as cmd 3")
        assertFalse(allowed(0x04, bytes(0x08, 0x04, 0x10, 0x2A, 0x3A, 0x02, 0x08, 0x01)), "cmd 4 with field 7")
        for (command in 0..300) {
            val frame = bytes(0x08) + varint(command) + ctrlBody
            assertEquals(command == 1, allowed(0x04, frame), "cmd=$command with a CTRL body")
            val off = bytes(0x08) + varint(command) + bytes(0x10, 0x2A, 0x32, 0x02, 0x08, 0x01)
            assertEquals(command == 3, allowed(0x04, off), "cmd=$command with a whitelist body")
        }
    }

    @Test
    fun `the START of the protocol fork's worked example passes and its fields are checked`() {
        // ithinkthisiscool-even-g2-protocol tests/test_g2_offline.py:115: payload `00 01000000 cb000000 f1537fac` +
        // the path (the JSON at :103-105 is 0xcb = 203 bytes, CRC at :110); Mentra EvenNotificationProtocol.kt:53-67
        val example = start(1, 0xCB)
        assertEquals("00 01 00 00 00 cb 00 00 00 f1 53 7f ac", example.take(13).joinToString(" ") { "%02x".format(it) })
        assertEquals("ALLOW svc=0xC4 cmd=-1 bytes=93", guard.decide(0xC4, example).line)
        assertTrue(allowed(0xC4, start(1, 1)), "length 1")
        assertTrue(allowed(0xC4, start(1, 4096)), "length 4096")
    }

    @Test
    fun `a START with file type 0, another type, length 0 or above 4096 is denied`() {
        assertFalse(allowed(0xC4, start(0, 0xCB)), "file type 0 (the whitelist file)")
        for (type in listOf(2L, 3L, 0x100L, 0xFFFFFFFFL)) assertFalse(allowed(0xC4, start(type, 0xCB)), "type $type")
        assertFalse(allowed(0xC4, start(1, 0)), "length 0")
        assertFalse(allowed(0xC4, start(1, 4097)), "length 4097")
        assertFalse(allowed(0xC4, start(1, 0xFFFFFFFFL)), "length 2^32-1")
    }

    @Test
    fun `a START with another path, a non-zero pad byte or not 93 bytes is denied`() {
        val other =
            listOf("user/notify_whitelist.jso", "user/notify_whitelist.json5", "user/other.json") +
                listOf("/user/notify_whitelist.json", "USER/NOTIFY_WHITELIST.JSON", "")
        for (name in other) assertFalse(allowed(0xC4, start(1, 0xCB, name.toByteArray())), "path '$name'")
        for (index in listOf(13, 38, 39, 60, 92)) {
            val padded = start(1, 0xCB).also { it[index] = (it[index] + 1).toByte() }
            assertFalse(allowed(0xC4, padded), "byte $index changed")
        }
        val good = start(1, 0xCB)
        assertFalse(allowed(0xC4, good.copyOf(92)), "92 bytes")
        assertFalse(allowed(0xC4, good + bytes(0)), "94 bytes")
        assertFalse(allowed(0xC4, good.copyOf().also { it[0] = 1 }), "cid 1 with a START body")
        assertFalse(allowed(0xC4, good.copyOf().also { it[0] = 2 }), "cid 2 with a START body")
    }

    @Test
    fun `DATA and RESULT_CHECK pass only as the one byte 01 and 02`() {
        // the protocol fork tests/test_g2_offline.py:117 (`... c4 00 01 ...`) and :120 (`... c4 00 02 ...`)
        assertEquals("ALLOW svc=0xC4 cmd=-1 bytes=1", guard.decide(0xC4, bytes(0x01)).line)
        assertTrue(allowed(0xC4, bytes(0x02)))
        for (cid in listOf(0x00, 0x03, 0x04, 0x08, 0xFF)) assertFalse(allowed(0xC4, bytes(cid)), "cid $cid")
        assertFalse(allowed(0xC4, bytes(0x01, 0x00)), "DATA with a byte after it")
        assertFalse(allowed(0xC4, bytes(0x02, 0x00)), "RESULT_CHECK with a byte after it")
        assertFalse(allowed(0xC4, ByteArray(0)), "empty")
    }

    @Test
    fun `the three services no longer sit in the denied-whole list and are classified by the row`() {
        assertEquals(setOf(0x03, 0x08, 0x81), FrameGuard.DENIED_SERVICES)
        assertEquals(setOf(0x04, 0xC4, 0xC5), NotifyRow.SERVICES)
        assertTrue(FrameGuard.CLASSIFIED_SERVICES.containsAll(NotifyRow.SERVICES))
        assertTrue(NotifyRow.SERVICES.none { it in FrameGuard.ALLOWED || it in FrameGuard.DENIED_COMMANDS })
        for (command in 0..300) {
            val bare = bytes(0x08) + varint(command)
            for (service in NotifyRow.SERVICES) assertFalse(allowed(service, bare), "svc=$service cmd=$command bare")
        }
    }

    @Test
    fun `the row leaves every other service to the other rows`() {
        val ctrlFrame = driverCtrl(1, 0, 5, 1)
        for (service in (0..255).filter { it !in NotifyRow.SERVICES }) {
            assertTrue(NotifyRow.admits(service, 1, ctrlFrame), "svc=$service")
            assertFalse(allowed(service, start(1, 0xCB)), "a START on svc=$service")
        }
        assertFalse(allowed(0xE0, ctrlFrame), "the CTRL bytes on the hub are not a hub row")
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
}
