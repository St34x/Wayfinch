// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The display-settings row `0x09:1` (T1.462): exactly the shapes of item 1 of "What must change" in the row's
 * display-controls reference survey (2026-11-15), bytes as there (`aa` = the magic, here 0x2A).
 */
class SettingsRowTest {
    private val guard = FrameGuard()

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** `08 01 10 2A 1A <len> <info>`: the frame the driver builds around one info message. */
    private fun write(vararg info: Int) = bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, info.size) + bytes(*info)

    /** One sub-message [field] holding one varint [valueField] = [value] (value < 128). */
    private fun one(
        field: Int,
        valueField: Int,
        value: Int,
    ) = write((field shl 3) or 2, 0x02, valueField shl 3, value)

    private fun allowed(payload: ByteArray) = guard.decide(0x09, payload).allowed

    @Test
    fun `the survey frames pass byte for byte`() {
        assertTrue(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x0A, 0x02, 0x10, 0x32)), "brightness level 50")
        assertTrue(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x0A, 0x02, 0x08, 0x01)), "auto on")
        assertTrue(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x0A, 0x02, 0x08, 0x00)), "auto off")
        assertTrue(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x32, 0x02, 0x08, 0x01)), "silent on")
        assertTrue(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x12, 0x02, 0x08, 0x06)), "height 6")
        assertTrue(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x1A, 0x02, 0x08, 0x02)), "distance 2")
        assertEquals("ALLOW svc=0x09 cmd=1 bytes=10", guard.decide(0x09, one(1, 2, 50)).line)
    }

    @Test
    fun `each allowed shape passes at both ends of its range`() {
        val ends =
            listOf(
                Triple(1, 1, 0..1), // brightness auto
                Triple(1, 2, 2..100), // brightness level
                Triple(2, 1, 0..12), // height
                Triple(3, 1, 0..2), // distance
                Triple(4, 1, 0..1), // head-up switch
                Triple(4, 2, 0..60), // head-up angle
                Triple(6, 1, 0..1), // silent mode
            )
        for ((field, valueField, range) in ends) {
            for (value in listOf(range.first, range.last)) {
                assertTrue(allowed(one(field, valueField, value)), "field=$field.$valueField value=$value")
            }
        }
    }

    @Test
    fun `a value outside its range is refused`() {
        val outside =
            listOf(1 to 1 to 2, 1 to 2 to 0, 1 to 2 to 1, 1 to 2 to 101, 2 to 1 to 13, 3 to 1 to 3, 4 to 1 to 2) +
                listOf(4 to 2 to 61, 6 to 1 to 2)
        for ((shape, value) in outside) {
            val (field, valueField) = shape
            assertFalse(allowed(one(field, valueField, value)), "field=$field.$valueField value=$value")
        }
    }

    @Test
    fun `each denied setting is refused, killAllFeature and wear included`() {
        // brightness calibration 3 / 4; info fields 5 wear, 7 page, 8 killAllFeature, 9 units, 10 gestures, 11 hand,
        // 12 device control, and fields no reference names
        assertFalse(allowed(one(1, 3, 1)), "brightness calibration field 3")
        assertFalse(allowed(one(1, 4, 1)), "brightness calibration field 4")
        for (field in listOf(5, 7, 8, 9, 10, 11, 12, 13, 15)) {
            for (valueField in 1..2) assertFalse(allowed(one(field, valueField, 1)), "field=$field.$valueField")
        }
        assertFalse(allowed(one(2, 2, 1)), "height has no field 2")
        assertFalse(allowed(one(3, 2, 1)), "distance has no field 2")
        assertFalse(allowed(one(6, 2, 1)), "silent has no field 2")
    }

    @Test
    fun `two sub-messages in one frame are refused`() {
        assertFalse(allowed(write(0x0A, 0x02, 0x08, 0x00, 0x0A, 0x02, 0x10, 0x32)), "auto 0 then level 50")
        assertFalse(allowed(write(0x0A, 0x02, 0x10, 0x32, 0x32, 0x02, 0x08, 0x01)), "brightness and silent")
        assertFalse(allowed(write(0x12, 0x02, 0x08, 0x04, 0x1A, 0x02, 0x08, 0x01)), "height and distance")
    }

    @Test
    fun `auto and level in one brightness message are refused`() {
        assertFalse(allowed(write(0x0A, 0x04, 0x08, 0x00, 0x10, 0x32)), "the vendored driver's old frame")
        assertFalse(allowed(write(0x0A, 0x04, 0x10, 0x32, 0x10, 0x33)), "two levels")
        assertFalse(allowed(write(0x22, 0x04, 0x08, 0x01, 0x10, 0x0F)), "head-up switch and angle together")
    }

    @Test
    fun `a frame that is not exactly command, magic and one info message is refused`() {
        assertFalse(allowed(bytes(0x08, 0x01)), "the command alone")
        assertFalse(allowed(bytes(0x08, 0x01, 0x1A, 0x04, 0x0A, 0x02, 0x10, 0x32)), "no magic")
        assertFalse(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x00)), "an empty info message")
        assertFalse(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x18, 0x05)), "info as a varint")
        assertFalse(allowed(one(1, 2, 50) + bytes(0x20, 0x01)), "an extra top-level field")
        assertFalse(allowed(one(1, 2, 50) + bytes(0x1A, 0x04, 0x0A, 0x02, 0x10, 0x32)), "a second info field")
        assertFalse(allowed(bytes(0x10, 0x2A, 0x08, 0x01, 0x1A, 0x04, 0x0A, 0x02, 0x10, 0x32)), "magic first")
        assertFalse(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x0A, 0x02, 0x12, 0x00)), "value as bytes")
        assertFalse(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x08, 0x01, 0x10, 0x32)), "no sub-message")
        assertFalse(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x05, 0x0A, 0x02, 0x10, 0x32)), "length past the end")
        assertFalse(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x0A, 0x02, 0x10, 0xB2)), "truncated varint")
    }

    @Test
    fun `the head-up row admits exactly the switch and the angle, one value each, and nothing wider`() {
        val headUp = { value: Int -> bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x22, 0x02, 0x08, value) }
        assertTrue(allowed(headUp(0)), "switch off")
        assertTrue(allowed(headUp(1)), "switch on")
        for (angle in listOf(0, 20, 40, 60)) {
            assertTrue(allowed(bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x22, 0x02, 0x10, angle)), "angle $angle")
        }
        assertFalse(allowed(headUp(2)), "switch 2")
        assertFalse(allowed(one(4, 2, 61)), "angle 61")
        assertFalse(allowed(one(4, 3, 1)), "calibration switch, field 3")
        assertFalse(allowed(one(4, 4, 1)), "calibration value, field 4")
        assertFalse(allowed(write(0x22, 0x04, 0x08, 0x01, 0x10, 0x1E)), "switch and angle in one message")
        assertFalse(allowed(write(0x22, 0x04, 0x10, 0x14, 0x10, 0x28)), "two angles")
        assertFalse(allowed(write(0x22, 0x00)), "an empty head-up message")
    }

    @Test
    fun `the read row and other services are untouched by the settings check`() {
        assertTrue(allowed(bytes(0x08, 0x02, 0x10, 0x2A, 0x22, 0x02, 0x08, 0x01)), "the settings read 0x09:2")
        assertTrue(SettingsRow.admits(0xE0, 1, bytes(0x08, 0x01)), "another service")
        assertTrue(SettingsRow.admits(0x09, 2, bytes(0x08, 0x02)), "another command")
        assertFalse(SettingsRow.admits(0x09, 1, bytes(0x08, 0x01)), "the row itself")
    }
}
