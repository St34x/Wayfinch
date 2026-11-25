// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import android.content.Context
import app.hudcompanion.g2driver.sgcs.G2
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.reflect.Modifier

/** The display-settings seam (hunks H12-H18): `Bridge.sendSettingsRead`, `sendSilentPush`, call sites. */
class DeviceSettingsSeamTest {
    private val seen = mutableListOf<DeviceSettings>()

    @AfterEach
    fun reset() {
        DriverHooks.listener = null
    }

    private fun listen(throwing: Boolean = false) {
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = error("no context in this test")

                override fun deviceSettings(settings: DeviceSettings) {
                    seen += settings
                    check(!throwing) { "listener broke" }
                }
            }
    }

    @Test
    fun `the read reply tags 2, 18, 3, 4 and 14 become one event, other tags are ignored`() {
        listen()
        Bridge.sendSettingsRead(mapOf(2 to 100, 18 to 1, 3 to 6, 4 to 1, 14 to 0, 12 to 87, 5 to byteArrayOf(1)))
        assertEquals(listOf(DeviceSettings(level = 100, auto = true, height = 6, distance = 1, silent = false)), seen)
    }

    @Test
    fun `a reply with none of the tags gives no event, a partial one gives the tags it has`() {
        listen()
        Bridge.sendSettingsRead(mapOf(12 to 87, 13 to 0))
        Bridge.sendSettingsRead(mapOf(14 to 1))
        assertEquals(listOf(DeviceSettings(silent = true)), seen)
        assertNull(Bridge.settingsOf(emptyMap()))
        assertNull(Bridge.settingsOf(mapOf(2 to byteArrayOf(1))), "a tag that is not a varint is not read")
    }

    @Test
    fun `the silent push carries the silent value only`() {
        listen()
        Bridge.sendSilentPush(true)
        Bridge.sendSilentPush(false)
        assertEquals(listOf(DeviceSettings(silent = true), DeviceSettings(silent = false)), seen)
    }

    @Test
    fun `a listener that throws loses the event and the driver goes on`() {
        listen(throwing = true)
        Bridge.sendSilentPush(true)
        Bridge.sendSettingsRead(mapOf(2 to 50))
        assertEquals(2, seen.size)
        DriverHooks.listener = null
        Bridge.sendSilentPush(true) // no listener: dropped
        assertEquals(2, seen.size)
    }

    @Test
    fun `the driver calls each seam once, in the read reply and in the silent push`() {
        val lines = File(G2Structure.moduleDir, "src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readLines()
        val read = lines.indices.filter { "Bridge.sendSettingsRead(fields)" in lines[it] }
        val push = lines.indices.filter { "Bridge.sendSilentPush(silentMode != 0)" in lines[it] }
        assertEquals(listOf(READ_LINE - 1), read)
        assertEquals(listOf(PUSH_LINE - 1), push)
        assertTrue(lines[READ_LINE - 1].trim().startsWith("setFullyConnected(); "), lines[READ_LINE - 1])
        assertTrue(lines[PUSH_LINE - 4].contains("private fun parseDeviceSendToApp"), lines[PUSH_LINE - 4])
    }

    @Test
    fun `setBrightness sends one value per frame and setSilentMode is no stub any more`() {
        val text = File(G2Structure.moduleDir, "src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readText()
        assertTrue("if (level < 0) brightnessW.writeInt32Field(1, " in text)
        assertTrue("if (level >= 0) brightnessW.writeInt32Field(2, level)" in text)
        assertTrue("if (autoMode || level < 0) return" in text)
        assertTrue("infoW.writeMessageField(6, modeW.toByteArray())" in text, "silent mode is field 6 of the info")
        val silent = text.substringAfter("override fun setSilentMode(enabled: Boolean) {").substringBefore("\n    }")
        assertTrue("TODO" !in silent && "sendG2SettingCommand(" in silent, silent)
        val dashboard = text.substringAfter("override fun showDashboard() {").substringBefore("\n    }\n")
        assertTrue("setDashboardDepthOnly(" !in dashboard, "the depth poke of showDashboard is not sent")
    }

    @Test
    fun `a basic read reply reads an absent head-up tag as off or 0, a present one as sent`() {
        // the captured reply (even-g2-protocol tests/test_g2_device_settings.py:63-64, :269-276): tag 1 = 1,
        // tag 8 = 30, no tag 7 (the glasses leave zero values out), no tags 4 and 14
        val captured = mapOf(1 to 1, 2 to 100, 3 to 6, 5 to byteArrayOf(1), 8 to 30, 10 to 1, 12 to 100, 18 to 1)
        val read = DeviceSettings(level = 100, auto = true, height = 6, headUp = false, headUpAngle = 30, unread = 0)
        assertEquals(read, Bridge.settingsOf(captured))
        val off = DeviceSettings(headUp = false, headUpAngle = 0, unread = 0)
        assertEquals(off, Bridge.settingsOf(mapOf(1 to 1, 12 to 87)))
        val on = DeviceSettings(headUp = true, headUpAngle = 45, unread = 0)
        assertEquals(on, Bridge.settingsOf(mapOf(1 to 1, 7 to 1, 8 to 45)))
    }

    @Test
    fun `a message without tag 1 leaves an absent head-up tag unknown`() {
        // the captured charging push (same file, lines 65-66): no tag 1, tag 8 = 30, no tag 7
        val push = mapOf(2 to 100, 3 to 6, 8 to 30, 10 to 1, 12 to 100, 13 to 1, 18 to 1)
        val read = DeviceSettings(level = 100, auto = true, height = 6, headUpAngle = 30)
        assertEquals(read, Bridge.settingsOf(push))
        assertEquals(DeviceSettings(headUp = true), Bridge.settingsOf(mapOf(7 to 1)))
        assertNull(Bridge.settingsOf(mapOf(12 to 87, 13 to 1)), "a push with no settings tag is no event")
    }

    @Test
    fun `tag 19 is the glasses' unread count, an absent one is 0 in a full snapshot and unknown in a push`() {
        // the captured reply ends `98 01 01` (even-g2-protocol tests/test_g2_device_settings.py:63-64): tag 19 = 1
        val captured =
            mapOf(1 to 1, 2 to 100, 3 to 6, 5 to byteArrayOf(1), 8 to 30, 10 to 1, 12 to 100, 18 to 1, 19 to 1)
        assertEquals(1, Bridge.settingsOf(captured)?.unread)
        assertEquals(0, Bridge.settingsOf(mapOf(1 to 1, 12 to 87))?.unread, "a full snapshot leaves a 0 out")
        assertEquals(DeviceSettings(unread = 4), Bridge.settingsOf(mapOf(19 to 4, 12 to 87)), "a push with the count")
        assertNull(Bridge.settingsOf(mapOf(2 to 100))?.unread, "a push without tag 1 and 19 says nothing of the count")
        assertEquals(0, Bridge.settingsOf(mapOf(1 to 1, 19 to byteArrayOf(1)))?.unread, "a non-varint 19 is not read")
    }

    @Test
    fun `the driver's public setHeadUpSwitch sends the upstream switch builder alone`() {
        val switch = G2::class.java.getMethod("setHeadUpSwitch", Boolean::class.javaPrimitiveType)
        assertTrue(Modifier.isPublic(switch.modifiers))
        val lines = File(G2Structure.moduleDir, "src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readLines()
        val body = lines.single { "fun setHeadUpSwitch(on: Boolean) {" in it }
        assertTrue("sendG2SettingCommand(G2SettingProto.setHeadUpSwitch(sendManager.nextMagicRandom(), on))" in body)
        assertEquals(1, body.split("sendG2SettingCommand(").size - 1, body)
    }

    private companion object {
        private const val READ_LINE = 5281
        private const val PUSH_LINE = 5318
    }
}
