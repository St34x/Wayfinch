// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.sgcs.G2
import app.hudcompanion.glasses.text.DriverRig
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.glasses.text.RigDriver
import app.hudcompanion.glasses.text.TestHooks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.462: the port's settings calls over the real vendored driver and a fake GATT, through the adapter's own gate:
 * byte for byte the frames of the row's display-controls reference survey of 2026-11-15 (after command
 * and magic), one setting per frame, and the read reply and the silent push back as [GlassesSettings].
 */
class SettingsDriverRunTest {
    private lateinit var rig: DriverRig
    private lateinit var glasses: G2GlassesText
    private lateinit var port: G2GlassesPort
    private val settingsFrames = CopyOnWriteArrayList<ByteArray>()
    private val settingsReads = AtomicInteger()

    @BeforeEach
    fun setUp() {
        TestHooks.reset()
        glasses =
            G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) {
                RigDriver(DriverRig().also { rig = it })
            }
        val adapterGate = DriverHooks.gate
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                val allowed = adapterGate.allow(service, payload)
                val command = if (allowed && service == SETTINGS && payload.size > 1) payload[1].toInt() else NONE
                if (command == SETTINGS_WRITE) settingsFrames += payload.copyOf()
                if (command == SETTINGS_READ) settingsReads.incrementAndGet()
                allowed
            }
        port = G2GlassesPort(glasses, CoroutineScope(Dispatchers.Unconfined))
        glasses.connect()
        rig.settle()
        settingsFrames.clear()
        settingsReads.set(0)
    }

    @AfterEach
    fun tearDown() {
        rig.g2.disconnect()
        TestHooks.reset()
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** A settings frame after `08 01 10 <magic>`: the info field and its sub-message, as the survey writes them. */
    private fun tails(): List<List<Int>> =
        settingsFrames.map { frame ->
            assertEquals(listOf(0x08, 0x01, 0x10), frame.take(3).map { it.toInt() and 0xFF }, "command and magic tag")
            val magicEnd = (3 until frame.size).first { frame[it].toInt() and 0x80 == 0 } // a 1- or 2-byte varint
            frame.drop(magicEnd + 1).map { it.toInt() and 0xFF }
        }

    @Test
    fun `manual brightness is the auto-0 frame, then the level frame, each passing the gate`() {
        assertTrue(port.setBrightness(50))
        assertEquals(listOf(AUTO_OFF, listOf(0x1A, 0x04, 0x0A, 0x02, 0x10, 0x32)), tails())
    }

    @Test
    fun `auto brightness is the auto frame alone, on or off`() {
        assertTrue(port.setAutoBrightness(true))
        assertTrue(port.setAutoBrightness(false))
        assertEquals(listOf(listOf(0x1A, 0x04, 0x0A, 0x02, 0x08, 0x01), AUTO_OFF), tails())
    }

    @Test
    fun `silent mode is the field 6 frame of the original app`() {
        assertTrue(port.setSilent(true))
        assertTrue(port.setSilent(false))
        val on = listOf(0x1A, 0x04, 0x32, 0x02, 0x08, 0x01)
        assertEquals(listOf(on, listOf(0x1A, 0x04, 0x32, 0x02, 0x08, 0x00)), tails())
    }

    @Test
    fun `position is the height frame, then the distance frame`() {
        assertTrue(port.setPosition(6, 2))
        val height = listOf(0x1A, 0x04, 0x12, 0x02, 0x08, 0x06)
        assertEquals(listOf(height, listOf(0x1A, 0x04, 0x1A, 0x02, 0x08, 0x02)), tails())
    }

    @Test
    fun `a level the gate refuses makes the call false, the auto-0 frame alone went out`() {
        assertFalse(port.setBrightness(1), "level 1 is under the floor 2 of the settings row")
        val denied = TestHooks.logLines.count { it.startsWith("DENY svc=0x09 cmd=1 ") }
        assertEquals(1, denied, "${TestHooks.logLines}")
        assertEquals(listOf(AUTO_OFF), tails(), "only the auto-0 frame passed the gate")
    }

    @Test
    fun `every settings call is refused without a link`() {
        glasses.release()
        assertFalse(port.setBrightness(50))
        assertFalse(port.setAutoBrightness(true))
        assertFalse(port.setSilent(true))
        assertFalse(port.setPosition(1, 1))
        assertFalse(port.setHeadUp(false))
        assertFalse(port.setHeadUpAngle(20))
        assertEquals(emptyList<ByteArray>(), settingsFrames.toList())
        assertEquals(0, settingsReads.get(), "no read either")
    }

    @Test
    fun `head-up off and on are the switch frame alone, each followed by one settings read`() {
        assertTrue(port.setHeadUp(false))
        assertEquals(listOf(HEAD_UP_OFF), tails())
        assertEquals(1, settingsReads.get())
        assertTrue(port.setHeadUp(true))
        assertEquals(listOf(HEAD_UP_OFF, HEAD_UP_ON), tails())
        assertEquals(2, settingsReads.get())
    }

    @Test
    fun `a head-up angle is the switch-on frame, then the angle frame, then one settings read`() {
        assertTrue(port.setHeadUpAngle(20))
        assertEquals(listOf(HEAD_UP_ON, angle(20)), tails())
        assertEquals(1, settingsReads.get())
        assertTrue(port.setHeadUpAngle(40))
        assertEquals(listOf(HEAD_UP_ON, angle(20), HEAD_UP_ON, angle(40)), tails())
        assertEquals(2, settingsReads.get())
    }

    @Test
    fun `the driver clamps the head-up angle to 0 and 60`() {
        assertTrue(port.setHeadUpAngle(75))
        assertTrue(port.setHeadUpAngle(-5))
        assertEquals(listOf(HEAD_UP_ON, angle(60), HEAD_UP_ON, angle(0)), tails())
    }

    private fun inbound(payload: ByteArray) {
        G2::class.java
            .getDeclaredMethod("handleG2SettingResponse", ByteArray::class.java)
            .apply { isAccessible = true }
            .invoke(rig.g2, payload)
    }

    @Test
    fun `the read reply tags 2, 18, 3, 4 and 14 and the silent push reach the port's settings`() {
        // cmd 2 reply, field 4: level 100 (2), height 6 (3), distance 1 (4), silent 0 (14), auto 1 (18)
        val reply = bytes(0x10, 0x64, 0x18, 0x06, 0x20, 0x01, 0x70, 0x00, 0x90, 0x01, 0x01)
        inbound(bytes(0x08, 0x02, 0x10, 0x05, 0x22, reply.size) + reply)
        val read = GlassesSettings(level = 100, auto = true, height = 6, distance = 1, silent = false)
        assertEquals(read, port.settings.value)
        inbound(bytes(0x08, 0x03, 0x10, 0x06, 0x2A, 0x02, 0x10, 0x01)) // cmd 3 push, field 5.2 = silent on
        assertEquals(read.copy(silent = true), port.settings.value)
    }

    @Test
    fun `a reply with no settings tag changes nothing, and the link going down forgets them`() {
        inbound(bytes(0x08, 0x02, 0x10, 0x05, 0x22, 0x02, 0x60, 0x57)) // battery 87 only
        assertEquals(GlassesSettings.UNKNOWN, port.settings.value)
        inbound(bytes(0x08, 0x03, 0x10, 0x06, 0x2A, 0x02, 0x10, 0x01))
        assertEquals(true, port.settings.value.silent)
        glasses.release()
        assertEquals(GlassesSettings.UNKNOWN, port.settings.value)
    }

    @Test
    fun `the captured read reply gives head-up off and angle 30, absent tag 7 being off, with one log line`() {
        inbound(payload(CAPTURED_READ))
        val read = GlassesSettings(level = 100, auto = true, height = 6, headUp = false, headUpAngle = 30, unread = 1)
        assertEquals(read, port.settings.value)
        val logged = TestHooks.logLines.filter { it.startsWith("settings: read brightness=100 ") }
        assertTrue(logged.any { it.endsWith(" headup=false angle=30 unread=1") }, "${TestHooks.logLines}")
    }

    @Test
    fun `tag 19 is the glasses' unread count, a push without it keeps the count and a link drop forgets it`() {
        inbound(bytes(0x08, 0x02, 0x10, 0x05, 0x22, 0x05, 0x08, 0x01, 0x98, 0x01, 0x03)) // tag 1, unread 3
        assertEquals(3, port.settings.value.unread)
        inbound(bytes(0x08, 0x03, 0x10, 0x06, 0x2A, 0x02, 0x10, 0x01)) // the silent push carries no count
        assertEquals(3, port.settings.value.unread)
        inbound(bytes(0x08, 0x02, 0x10, 0x07, 0x22, 0x04, 0x08, 0x01, 0x60, 0x57)) // full snapshot, no tag 19 = 0
        assertEquals(0, port.settings.value.unread)
        assertTrue(TestHooks.logLines.any { it.startsWith("settings: read ") && it.endsWith(" unread=0") })
        glasses.release()
        assertEquals(null, port.settings.value.unread)
    }

    @Test
    fun `refreshSettings sends one settings read and no write, and nothing without a link`() {
        assertTrue(port.refreshSettings())
        assertEquals(1, settingsReads.get())
        assertEquals(emptyList<ByteArray>(), settingsFrames.toList())
        glasses.release()
        assertFalse(port.refreshSettings())
        assertEquals(1, settingsReads.get())
    }

    @Test
    fun `a delivered notification asks the glasses for one settings read, a failed one does not`() {
        val hooks = checkNotNull(DriverHooks.listener)
        hooks.typed(DELIVERY, mapOf("notificationId" to "k1", "status" to "failed", "reason" to "session_dead"))
        assertEquals(0, settingsReads.get(), "no read after a failed delivery")
        hooks.typed(DELIVERY, mapOf("notificationId" to "k1", "status" to "delivered", "reason" to ""))
        assertEquals(1, settingsReads.get(), "one read after the delivery")
        assertEquals(emptyList<ByteArray>(), settingsFrames.toList())
    }

    @Test
    fun `a full reply with no head-up tags reads off and 0, a push without tag 1 keeps what was known`() {
        inbound(bytes(0x08, 0x02, 0x10, 0x05, 0x22, 0x06, 0x08, 0x01, 0x38, 0x01, 0x40, 0x28)) // tag 1, on, 40
        assertEquals(GlassesSettings(headUp = true, headUpAngle = 40, unread = 0), port.settings.value)
        inbound(payload(CAPTURED_CHARGING_PUSH)) // no tag 1: tag 8 = 30, tag 7 absent = unknown, so "on" stays
        assertEquals(true, port.settings.value.headUp)
        assertEquals(30, port.settings.value.headUpAngle)
        inbound(bytes(0x08, 0x02, 0x10, 0x07, 0x22, 0x04, 0x08, 0x01, 0x60, 0x57)) // tag 1 and battery only
        assertEquals(false, port.settings.value.headUp)
        assertEquals(0, port.settings.value.headUpAngle)
        glasses.release()
        assertEquals(GlassesSettings.UNKNOWN, port.settings.value)
    }

    /** The payload of a captured frame: without its 8-byte header and its 2-byte CRC. */
    private fun payload(frame: String): ByteArray {
        val bytes = frame.split(' ').map { it.toInt(16).toByte() }
        return bytes.subList(HEADER, bytes.size - CRC).toByteArray()
    }

    private fun angle(degrees: Int) = listOf(0x1A, 0x04, 0x22, 0x02, 0x10, degrees)

    private companion object {
        private const val SETTINGS = 0x09
        private const val SETTINGS_WRITE = 1
        private const val SETTINGS_READ = 2
        private const val NONE = -1
        private const val HEADER = 8
        private const val CRC = 2

        /** The driver's typed event of a finished notification transfer (`Bridge.sendTypedMessage`). */
        private const val DELIVERY = "native_notification_delivery"
        val AUTO_OFF = listOf(0x1A, 0x04, 0x0A, 0x02, 0x08, 0x00)
        val HEAD_UP_OFF = listOf(0x1A, 0x04, 0x22, 0x02, 0x08, 0x00)
        val HEAD_UP_ON = listOf(0x1A, 0x04, 0x22, 0x02, 0x08, 0x01)

        /** The captured read reply `RX_READ` of even-g2-protocol `tests/test_g2_device_settings.py:63-64`. */
        private const val CAPTURED_READ =
            "aa 12 b6 2e 01 01 09 00 08 02 10 3b 22 26 08 01 10 64 18 06 2a 08 32 2e 33 2e 30 2e 32 34 " +
                "32 08 32 2e 33 2e 30 2e 32 34 40 1e 50 01 60 64 90 01 01 98 01 01 ae 48"

        /** The captured charging push `RX_PUSH_CHARGING` (no tag 1) of the same file, lines 65-66. */
        private const val CAPTURED_CHARGING_PUSH =
            "aa 12 ec 2f 01 01 09 01 08 02 10 a6 01 22 26 10 64 18 06 2a 08 32 2e 33 2e 30 2e 32 " +
                "34 32 08 32 2e 33 2e 30 2e 32 34 40 1e 50 01 60 64 68 01 90 01 01 98 01 01 47 54"
    }
}
