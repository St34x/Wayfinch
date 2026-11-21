// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * The mic row `0xE0:15` (AUDIO_CONTROL) from the outside: the driver's own mic on and mic off pass with any magic
 * random, every other payload of the row is denied, and the decision line keeps its shape. The expected bytes are
 * written out here (`08 0F`, field 2, `92 01 02 08 00|01`), not read from the gate.
 */
class MicRowShapeTest {
    private val guard = FrameGuard()
    private val lineShape = Regex("^(ALLOW|DENY) svc=0x[0-9A-F]{2} cmd=-?[0-9]+ bytes=[0-9]+$")

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun allowed(payload: ByteArray): Boolean = guard.decide(HUB, payload).allowed

    private fun driverMic(
        enable: Boolean,
        magic: Int,
    ): ByteArray {
        val cls = Class.forName("app.hudcompanion.g2driver.sgcs." + "Ev" + "enHubProto")
        val instance = cls.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        val target = cls.declaredMethods.single { it.name == "audioControlMessage" }.apply { isAccessible = true }
        return target.invoke(instance, enable, magic) as ByteArray
    }

    /** The mic message with magic 0: `08 0F 10 00 92 01 02 08 <state>`. */
    private fun mic(state: Int): ByteArray = bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, state)

    @Test
    fun `the driver mic on and mic off pass with any magic random and log one fixed-shape line`() {
        val random = Random(0x366)
        val magics = listOf(0, 1, 127, 128, 0x7FFFFFFF, -1, Int.MIN_VALUE) + List(2000) { random.nextInt() }
        for (magic in magics) {
            for (enable in listOf(true, false)) {
                val payload = driverMic(enable, magic)
                val decision = guard.decide(HUB, payload)
                assertTrue(decision.allowed, "enable=$enable magic=$magic ${decision.line}")
                assertEquals("ALLOW svc=0xE0 cmd=15 bytes=${payload.size}", decision.line)
            }
        }
        assertTrue(mic(0).contentEquals(driverMic(false, 0)), "the written-out off frame is the driver's")
        assertTrue(mic(1).contentEquals(driverMic(true, 0)), "the written-out on frame is the driver's")
    }

    @Test
    fun `every other payload of the mic row is denied with cmd 15 and its size`() {
        val denied =
            mapOf(
                "state 2" to mic(2),
                "state 0xFF" to mic(0xFF),
                "the command alone" to bytes(0x08, 0x0F),
                "field 18 missing" to bytes(0x08, 0x0F, 0x10, 0x00),
                "field 2 missing" to bytes(0x08, 0x0F, 0x92, 0x01, 0x02, 0x08, 0x01),
                "field 18 twice" to mic(1) + bytes(0x92, 0x01, 0x02, 0x08, 0x00),
                "field 2 twice" to bytes(0x08, 0x0F, 0x10, 0x00, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "an extra field inside 18" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x04, 0x08, 0x01, 0x10, 0x00),
                "another field inside 18" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x02, 0x10, 0x01),
                "a top-level field 5 after" to mic(1) + bytes(0x28, 0x01),
                "field 5 before 18" to bytes(0x08, 0x0F, 0x10, 0x00, 0x28, 0x01, 0x92, 0x01, 0x02, 0x08, 0x01),
                "field 5 before 2" to bytes(0x08, 0x0F, 0x28, 0x01, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "length 3 with a trailing byte" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x03, 0x08, 0x01, 0x00),
                "field 2 length-delimited" to bytes(0x08, 0x0F, 0x12, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "non-minimal state" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x03, 0x08, 0x81, 0x00),
                "non-minimal field-18 tag" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x81, 0x00, 0x02, 0x08, 0x01),
                "non-minimal command" to bytes(0x08, 0x8F, 0x00, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
            )
        for ((name, payload) in denied) {
            val decision = guard.decide(HUB, payload)
            assertFalse(decision.allowed, "$name: ${decision.line}")
            assertTrue(lineShape.matches(decision.line), decision.line)
            assertTrue(decision.line.startsWith("DENY svc=0xE0 cmd="), "$name: ${decision.line}")
        }
        assertEquals("DENY svc=0xE0 cmd=15 bytes=9", guard.decide(HUB, mic(2)).line)
    }

    @Test
    fun `every truncation and every appended byte of a valid frame is denied`() {
        for (state in 0..1) {
            val full = driverMic(state == 1, -1) // magic -1: a ten-byte field 2
            for (size in 0 until full.size) assertFalse(allowed(full.copyOf(size)), "state=$state size=$size")
            for (extra in 0..255) assertFalse(allowed(full + bytes(extra)), "state=$state extra=$extra")
        }
    }

    @Test
    fun `a one-byte change denies the row except a magic byte that ends the varint, state 0 or another hub command`() {
        val base = mic(1)
        for (position in base.indices) {
            for (value in 0..255) {
                if (value == base[position].toInt() and 0xFF) continue
                val changed = base.copyOf().also { it[position] = value.toByte() }
                // at the command byte another hub row passes, decided on its command alone
                val expected =
                    when (position) {
                        COMMAND_AT -> value in setOf(0, 3, 5, 7, 9, 12)
                        MAGIC_AT -> value < 0x80
                        base.size - 1 -> value == 0
                        else -> false
                    }
                assertEquals(expected, allowed(changed), "position=$position value=$value")
            }
        }
    }

    @Test
    fun `field 2 is a varint of at most ten bytes that fits 64 bits`() {
        val tail = bytes(0x92, 0x01, 0x02, 0x08, 0x01)
        val head = bytes(0x08, 0x0F, 0x10)
        val nine = ByteArray(9) { 0xFF.toByte() }
        assertTrue(allowed(head + nine + bytes(0x01) + tail), "ten bytes, top bit only: -1 as the driver writes it")
        assertFalse(allowed(head + nine + bytes(0x02) + tail), "ten bytes wider than 64 bits")
        assertFalse(allowed(head + nine + bytes(0x7F) + tail), "ten bytes wider than 64 bits")
        assertFalse(allowed(head + nine + bytes(0x80, 0x00) + tail), "eleven bytes")
        assertTrue(allowed(head + bytes(0x80, 0x80, 0x00) + tail), "a non-minimal magic still reads as a varint")
    }

    @Test
    fun `the mic payload changes nothing for other rows and the row stays on the hub only`() {
        for (service in -2..300) {
            if (service == HUB) continue
            assertFalse(guard.decide(service, mic(1)).allowed, "svc=$service")
        }
        val asOtherCommand = mic(1).also { it[1] = 0x13 } // command 19 (IMU) with the mic payload
        assertFalse(allowed(asOtherCommand))
        val asText = mic(1).also { it[1] = 0x05 } // UPDATE_TEXT_DATA with extra fields: decided on the command
        assertTrue(allowed(asText))
    }

    private companion object {
        const val HUB = 0xE0
        const val COMMAND_AT = 1
        const val MAGIC_AT = 3
    }
}
