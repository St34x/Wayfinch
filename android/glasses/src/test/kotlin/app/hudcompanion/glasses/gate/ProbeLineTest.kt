// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.glasses.text.log.LogMask
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

/**
 * T1.458 display-state probe, T1.460 decoded values: field numbers with their varint values (nested messages in
 * braces) and the field numbers for 0x0D 0x01 0x04 0x0E 0x81, field numbers only for 0x09 cmd 3. The 0x0D frames are
 * the shapes of APK 5158's `probe: in` lines (6, 8 and 9 bytes, fields `1,3b`); the log gave no values, so the values
 * here are placeholders.
 */
class ProbeLineTest {
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /** 6 bytes, fields 1,3b: the idle / close frame of APK 5158. */
    private val idle6 = bytes(0x08, 0x01, 0x1A, 0x02, 0x08, 0x02)

    /** 8 bytes, fields 1,3b: the frame 3-7 ms after each WAKE_UP. */
    private val open8 = bytes(0x08, 0x01, 0x1A, 0x04, 0x08, 0x02, 0x10, 0x01)

    /** 9 bytes, fields 1,3b: the second frame about 0.5 s after each EXIT. */
    private val close9 = bytes(0x08, 0x01, 0x1A, 0x05, 0x08, 0x03, 0x10, 0x96, 0x01)

    @Test
    fun `a 0x0D frame shows arm, size, decoded values and field numbers, and so does every other value service`() {
        assertEquals(
            "probe: in arm=L sid=0x0D bytes=4 decoded=1=1,3={} fields=1,3b",
            ProbeLine.of(0x0D, bytes(0x08, 0x01, 0x1A, 0x00), "L"),
        )
        assertEquals(
            "probe: in arm=R sid=0x0D bytes=6 decoded=1=1,3={1=2} fields=1,3b",
            ProbeLine.of(0x0D, idle6, "R"),
        )
        assertEquals(
            "probe: in arm=R sid=0x0D bytes=8 decoded=1=1,3={1=2,2=1} fields=1,3b",
            ProbeLine.of(0x0D, open8, "R"),
        )
        assertEquals(
            "probe: in arm=R sid=0x0D bytes=9 decoded=1=1,3={1=3,2=150} fields=1,3b",
            ProbeLine.of(0x0D, close9, "R"),
        )
        for (sid in listOf(0x01, 0x04, 0x0E, 0x81)) {
            assertEquals(
                "probe: in arm=L sid=0x%02X bytes=2 decoded=1=5 fields=1".format(Locale.ROOT, sid),
                ProbeLine.of(sid, bytes(0x08, 0x05), "L"),
            )
        }
        assertEquals("probe: in arm=L sid=0x81 bytes=1 decoded= fields=?", ProbeLine.of(0x81, bytes(0x08), "L"))
    }

    @Test
    fun `the real 0x0D shapes keep their values through the log mask, the old hex form did not`() {
        for (frame in listOf(idle6, open8, close9)) {
            val line = ProbeLine.of(0x0D, frame, "R") ?: error("no line")
            assertEquals(line, LogMask.mask(line), "the mask leaves the decoded line unchanged")
        }
        // planted: the T1.458 form of the 6-byte frame (12 hex digits) is what the APK 5158 export showed as <address>
        val old = "probe: in arm=R sid=0x0D bytes=6 hex=08011a020802 fields=1,3b"
        assertTrue("<address>" in LogMask.mask(old), LogMask.mask(old))
    }

    @Test
    fun `a length-delimited field that is no message shows its size only, never its bytes`() {
        val text = bytes(0x08, 0x01, 0x1A, 0x03) + "abc".encodeToByteArray() // 'a' = 0x61 is a wire type 1 tag
        val line = ProbeLine.of(0x01, text, "L") ?: error("no line")
        assertEquals("probe: in arm=L sid=0x01 bytes=7 decoded=1=1,3:b3 fields=1,3b", line)
        assertFalse("abc" in line || "616263" in line, line)
    }

    @Test
    fun `only the fields within the first 64 bytes are decoded, a longer payload ends with a plus`() {
        val long = ByteArray(70) { if (it % 2 == 0) 0x08 else 0x05 } // 35 fields 1=5
        val line = ProbeLine.of(0x0E, long, "L") ?: error("no line")
        val decoded = line.substringAfter("decoded=").substringBefore(" fields=")
        assertEquals(List(32) { "1=5" }.joinToString(",") + "+", decoded)
        val cut = bytes(0x08, 0x01) + bytes(0x1A, 0x40) + ByteArray(64) // field 3 ends past byte 64
        val cutLine = ProbeLine.of(0x0D, cut, "L").orEmpty()
        assertEquals("1=1+", cutLine.substringAfter("decoded=").substringBefore(" "))
        val junk = ProbeLine.of(0x0E, ByteArray(100) { 0x01 }, "L")
        assertEquals("probe: in arm=L sid=0x0E bytes=100 decoded=+ fields=?", junk)
        assertEquals(64, ProbeLine.MAX_BYTES)
    }

    @Test
    fun `0x09 command 3 shows field numbers only, other commands and services nothing`() {
        val sendToApp = bytes(0x08, 0x03, 0x10, 0x07, 0x2A, 0x02, 0x08, 0x01)
        assertEquals("probe: in arm=R sid=0x09 cmd=3 bytes=8 fields=1,2,5b", ProbeLine.of(0x09, sendToApp, "R"))
        assertNull(ProbeLine.of(0x09, bytes(0x08, 0x02, 0x10, 0x07), "R"))
        assertNull(ProbeLine.of(0x07, bytes(0x08, 0x01), "L"), "Even AI has its own line")
        assertNull(ProbeLine.of(0xE0, bytes(0x08, 0x01), "L"))
        assertEquals(setOf(0x0D, 0x01, 0x04, 0x0E, 0x81, 0x09), ProbeLine.SERVICES)
        assertEquals(app.hudcompanion.g2driver.DriverHooks.PROBE_SERVICES, ProbeLine.SERVICES)
    }
}
