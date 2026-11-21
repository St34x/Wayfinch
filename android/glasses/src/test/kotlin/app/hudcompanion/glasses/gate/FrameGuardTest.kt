// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FrameGuardTest {
    private val guard = FrameGuard()
    private val lineShape = Regex("^(ALLOW|DENY) svc=0x[0-9A-F]{2} cmd=-?[0-9]+ bytes=[0-9]+$")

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

    private fun frame(command: Int): ByteArray = byteArrayOf(0x08) + varint(command)

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun allowed(
        service: Int,
        payload: ByteArray,
    ) = guard.decide(service, payload).allowed

    /** The text-page rows of the first gate, proven on the glasses. */
    private val minRows =
        setOf(0x80 to 4, 0x80 to 5, 0x80 to 128, 0x80 to 14, 0x09 to 2) +
            listOf(0, 5, 7, 9, 12).map { 0xE0 to it }

    /** The rows added since: the image upload `UPDATE_IMAGE_RAW_DATA` and the mic row `AUDIO_CONTROL` (on, off). */
    private val expectedRows = minRows + (0xE0 to 3) + (0xE0 to 15)

    /** The dashboard-widget rows: payload-checked, so no bare or mic-shaped frame passes them (WidgetRowTest). */
    private val widgetRows = setOf(0x01 to 2, 0x01 to 4, 0x0C to 2)

    /** The driver's mic message for [command]: field 2 = 0, field 18 = `08 01` (mic on). */
    private fun micShaped(command: Int): ByteArray = frame(command) + bytes(0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01)

    @Test
    fun `the image upload and the mic row are the rows beyond the text rows, IMU control is not`() {
        assertEquals(setOf(0xE0 to 3, 0xE0 to 15), expectedRows - minRows)
        assertTrue(allowed(0xE0, frame(3)))
        assertTrue(allowed(0xE0, micShaped(15)))
        assertFalse(allowed(0xE0, frame(15)), "the mic row needs the mic payload, the command alone is denied")
        assertFalse(allowed(0xE0, frame(19)))
        assertFalse(allowed(0xE0, micShaped(19)))
        assertEquals(setOf(19), FrameGuard.DENIED_COMMANDS[0xE0], "IMU control is denied by name")
        for (command in listOf(3, 15)) {
            assertFalse(command in FrameGuard.DENIED_COMMANDS[0xE0].orEmpty(), "cmd=$command is in one table only")
        }
    }

    @Test
    fun `the sweep of services 0-255 and commands 0-300 allows exactly the hardware-proven rows`() {
        val got = mutableSetOf<Pair<Int, Int>>()
        for (service in 0..255) {
            for (command in 0..300) {
                if (allowed(service, frame(command)) || allowed(service, micShaped(command))) got += service to command
            }
        }
        assertEquals(expectedRows, got)
        assertTrue(got.none { it in widgetRows }, "a widget row passes only its exact frames")
    }

    @Test
    fun `the forbidden services are denied with any command`() {
        val services = listOf(0x03, 0x08, 0x81) // 0x07 (T1.430a), 0x01 (T1.457), 0x04/0xC4/0xC5 (NotifyRow) have rows
        assertEquals(services.toSet(), FrameGuard.DENIED_SERVICES)
        for (service in services) {
            for (command in 0..300) assertFalse(allowed(service, frame(command)), "svc=$service cmd=$command")
        }
    }

    @Test
    fun `the forbidden commands and the three rows dropped on hardware are denied by name`() {
        val rows =
            listOf(0x80 to 6, 0xE0 to 19, 0x10 to 1, 0x0D to 0, 0x07 to 6, 0x07 to 10)
        for ((service, command) in rows) {
            assertTrue(command in FrameGuard.DENIED_COMMANDS[service].orEmpty(), "listed svc=$service cmd=$command")
            assertFalse(allowed(service, frame(command)), "svc=$service cmd=$command")
            assertFalse(allowed(service, micShaped(command)), "svc=$service cmd=$command, mic payload")
        }
        val denied = FrameGuard.DENIED_COMMANDS
        assertTrue(FrameGuard.ALLOWED.none { (service, commands) -> commands.any { it in denied[service].orEmpty() } })
    }

    @Test
    fun `a service id outside 0-255 is denied even with an allowed command`() {
        for (service in listOf(-1, -128, 256, 0x180, 0x1E0, Int.MAX_VALUE, Int.MIN_VALUE)) {
            val decision = guard.decide(service, frame(5))
            assertFalse(decision.allowed, "svc=$service")
            assertTrue(lineShape.matches(decision.line), decision.line)
            assertTrue(decision.line.startsWith("DENY svc=0x"), decision.line)
            assertTrue(decision.line.contains(" cmd=-1 "), "an out-of-range id reads as no command: ${decision.line}")
        }
    }

    @Test
    fun `a payload without a well-formed field 1 is denied with cmd -1`() {
        val bad =
            listOf(
                ByteArray(0),
                bytes(0x10, 0x05), // first byte is not tag 0x08
                bytes(0x08), // tag only
                bytes(0x08, 0x80), // truncated varint
                bytes(0x08, 0x80, 0x80, 0x80, 0x80, 0x80), // continuation bit on the fifth byte
                bytes(0x08, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F), // above Int.MAX_VALUE
            )
        for (payload in bad) {
            val decision = guard.decide(0xE0, payload)
            assertFalse(decision.allowed)
            assertEquals("DENY svc=0xE0 cmd=-1 bytes=${payload.size}", decision.line)
        }
    }

    @Test
    fun `a non-minimal varint decodes as protobuf does`() {
        assertTrue(allowed(0x80, bytes(0x08, 0x84, 0x00))) // 4 = AUTHENTICATION
        assertFalse(allowed(0x80, bytes(0x08, 0x86, 0x00))) // 6 = RING_CONNECT_INFO
    }

    @Test
    fun `a second field 1 is denied, a protobuf decoder would keep the last value`() {
        assertFalse(allowed(0x80, bytes(0x08, 0x04, 0x08, 0x06)))
        assertFalse(allowed(0x80, bytes(0x08, 0x04, 0x08, 0x04)))
        assertFalse(allowed(0x80, bytes(0x08, 0x04, 0x0A, 0x00))) // field 1 again, as a length-delimited field
    }

    @Test
    fun `a tag above 32 bits is denied, a decoder that keeps 32 bits would read it as field 1 again`() {
        // second tag 88 80 80 80 10 = 0x1_0000_0008: a 32-bit decoder reads field 1 again, last value 6 wins
        val wide = bytes(0x08, 0x04, 0x88, 0x80, 0x80, 0x80, 0x10, 0x06)
        val decision = guard.decide(0x80, wide)
        assertFalse(decision.allowed)
        assertEquals("DENY svc=0x80 cmd=-1 bytes=8", decision.line)
        // the widest 32-bit tag (field 0x1FFFFFFF, varint) is still an ordinary unknown field
        assertTrue(allowed(0x80, bytes(0x08, 0x04, 0xF8, 0xFF, 0xFF, 0xFF, 0x0F, 0x01)))
    }

    @Test
    fun `field number 0 is denied`() {
        assertFalse(allowed(0x80, bytes(0x08, 0x04, 0x00, 0x00))) // tag 0
        assertFalse(allowed(0x80, bytes(0x08, 0x04, 0x02, 0x00))) // field 0, length-delimited
        assertFalse(allowed(0x80, bytes(0x08, 0x04, 0x80, 0x00, 0x00))) // non-minimal tag 0
    }

    @Test
    fun `the top-level walk skips wire types 0 1 2 and 5 and denies on 3 4 6 7 or truncation`() {
        val skipped =
            listOf(
                bytes(0x08, 0x04, 0x10, 0x07), // field 2 varint
                bytes(0x08, 0x04, 0x19, 1, 2, 3, 4, 5, 6, 7, 8), // field 3 fixed64
                bytes(0x08, 0x04, 0x12, 0x02, 0x41, 0x42), // field 2 length-delimited
                bytes(0x08, 0x04, 0x25, 1, 2, 3, 4), // field 4 fixed32
            )
        for (payload in skipped) assertTrue(allowed(0x80, payload), payload.toList().toString())
        val denied =
            listOf(
                bytes(0x08, 0x04, 0x13), // start group
                bytes(0x08, 0x04, 0x14), // end group
                bytes(0x08, 0x04, 0x16),
                bytes(0x08, 0x04, 0x17),
                bytes(0x08, 0x04, 0x12, 0x05, 0x41), // length beyond the payload
                bytes(0x08, 0x04, 0x19, 1), // truncated fixed64
                bytes(0x08, 0x04, 0x25, 1, 2), // truncated fixed32
                bytes(0x08, 0x04, 0x10), // truncated varint value
            )
        for (payload in denied) assertFalse(allowed(0x80, payload), payload.toList().toString())
    }

    @Test
    fun `the decision line holds service, command and size only, never payload bytes`() {
        val text = "Hello glasses"
        val marker = ByteArray(16) { (0xA0 + it).toByte() }
        val address = listOf("C4", "11", "22", "33", "44", "55").joinToString(":")
        val payload = byteArrayOf(0x08, 0x05, 0x12, 0x2E) + text.toByteArray() + marker + address.toByteArray()
        val line = guard.decide(0xE0, payload).line
        assertTrue(lineShape.matches(line), line)
        assertEquals("ALLOW svc=0xE0 cmd=5 bytes=${payload.size}", line)
        assertFalse(line.contains(text) || line.contains(address))
        assertFalse(line.lowercase().contains(marker.joinToString("") { "%02x".format(it) }))
    }

    @Test
    fun `main has one table and no profile`() {
        assertEquals(setOf(0x80, 0x09, 0xE0, 0x07, 0x01, 0x0C, 0x1F), FrameGuard.ALLOWED.keys)
        val source =
            java.io
                .File("src/main/kotlin")
                .walkTopDown()
                .filter { it.isFile }
        for (file in source) {
            assertFalse(Regex("UPSTREAM_SAFE|GuardProfile|profile").containsMatchIn(file.readText()), file.name)
        }
    }
}
