// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.bluetooth.BluetoothGattCallback
import android.content.Context
import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.NativeNotificationConfig
import app.hudcompanion.g2driver.sgcs.G2
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The real `G2` driver over the fake GATT ([DriverRig]): what its own connect restart of the notification session
 * (`setFullyConnected` -> `restartNotificationSession`) asks the frame gate to build on the notification service
 * `0x04` and the file services `0xC4`/`0xC5`. The gate records every frame and denies it, so a frame counts even
 * though the fake GATT would refuse the write.
 */
class NotifyDriverRunTest {
    private val asked = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
    private val notificationServices = setOf(0x04, 0xC4, 0xC5)

    @BeforeEach
    fun setUp() {
        TestHooks.reset()
        DeviceStore.apply("glasses", "fullyBooted", false)
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = TestHooks.context

                override fun owns(callback: BluetoothGattCallback): Boolean = true
            }
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                if (service in notificationServices) asked += service to payload.copyOf()
                false
            }
    }

    @AfterEach
    fun tearDown() {
        DeviceStore.apply("glasses", "fullyBooted", false)
        TestHooks.reset()
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** (service, payload hex without field 2, the magic varint) of every recorded frame. */
    private fun recorded(): List<Pair<Int, String>> =
        asked.map { (service, p) ->
            var end = MAGIC_AT
            while ((p[end].toInt() and CONTINUES) != 0) end++
            service to hex(p.copyOfRange(0, MAGIC_AT - 1) + p.copyOfRange(end + 1, p.size))
        }

    private fun settle(rig: DriverRig) {
        Thread.sleep(SETTLE_MS) // the driver waits 400 ms between its two control frames
        rig.settle()
    }

    /** A reconnect as the driver sees it: the link drops (not booted), then both arms authenticate again. */
    private fun reconnect(rig: DriverRig) {
        DeviceStore.apply("glasses", "fullyBooted", false)
        rig.answerAuth()
        settle(rig)
    }

    @Test
    fun `connect and reconnect with notifications off build no frame on 0x04, 0xC4 or 0xC5`() {
        val rig = DriverRig()
        rig.connect()
        settle(rig)
        reconnect(rig)
        assertEquals(true, DeviceStore.get("glasses", "fullyBooted"), "the connect did not complete")
        assertEquals(emptyList<Pair<Int, String>>(), recorded())
    }

    @Test
    fun `control - with the stored config on, the same connect builds CTRL then the whitelist off`() {
        val rig = DriverRig()
        val on = NativeNotificationConfig(enabled = true, autoDisplay = false, durationSeconds = 5, doNotDisturb = true)
        rig.setField("notificationConfig", on)
        rig.connect()
        settle(rig)
        assertEquals(listOf(0x04 to "08011a080801100018052801", 0x04 to "080332020801"), recorded())
    }

    @Test
    fun `an explicit configure off while connected builds exactly one CTRL with enable 0`() {
        val rig = DriverRig()
        rig.connect()
        settle(rig)
        rig.setField("notificationConfig", NativeNotificationConfig())
        G2::class.java
            .getDeclaredMethod("restartNotificationSession")
            .apply { isAccessible = true }
            .invoke(rig.g2)
        settle(rig)
        assertEquals(listOf(0x04 to "08011a080800100018052801"), recorded())
    }

    private companion object {
        const val SETTLE_MS = 1000L

        /** Field 1 is `08 0x`, the tag of field 2 (`10`) follows at 2, its varint value starts at 3. */
        const val MAGIC_AT = 3
        const val CONTINUES = 0x80
    }
}
