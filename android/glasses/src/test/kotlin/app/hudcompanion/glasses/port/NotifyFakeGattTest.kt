// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.text.DriverRig
import app.hudcompanion.glasses.text.FakeAndroid
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.glasses.text.RigDriver
import app.hudcompanion.glasses.text.TestHooks
import app.hudcompanion.glasses.text.TextDriver
import app.hudcompanion.glasses.text.postInline
import app.hudcompanion.notifications.NotificationIntake
import app.hudcompanion.notifications.PhoneNotificationListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** [RigDriver] plus the driver's notification calls (the adapter's real ones are `G2TextDriver`'s). */
private class NotifyRigDriver(
    rig: DriverRig,
) : TextDriver by RigDriver(rig) {
    override val notifications: NotificationWriter = G2NotificationWriter(rig.g2)
}

/** Settings kept in a map, safe for the driver's threads. */
private class SharedMemory : SettingsStorage {
    private val values = HashMap<String, String>()

    override fun read(name: String): String? = synchronized(values) { values[name] }

    override fun write(
        name: String,
        text: String,
    ) {
        synchronized(values) { values[name] = text }
    }
}

/**
 * The notification path over the real vendored driver and a fake GATT, behind the gate the adapter installs
 * (`FrameGuard`): the controls of each tap and connect on `0x04`, a synthetic post through the listener, the intake,
 * the send queue and [GlassesNotifications] into the driver, and the driver's delivery event back through the
 * adapter's hooks. With the master off nothing is built on `0x04`, `0xC4` or `0xC5`. (The file frames themselves
 * need the platform org.json: the emulator test sends them.)
 */
class NotifyFakeGattTest {
    private lateinit var rig: DriverRig
    private lateinit var glasses: G2GlassesText
    private lateinit var notifications: GlassesNotifications
    private lateinit var intake: NotificationIntake
    private val settings = SettingsStore(SharedMemory(), { })
    private val asked = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
    private val denied = CopyOnWriteArrayList<Int>()
    private val lines = CopyOnWriteArrayList<String>()

    @BeforeEach
    fun setUp() {
        TestHooks.reset()
        DeviceStore.apply("glasses", "fullyBooted", false)
        glasses =
            G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) {
                NotifyRigDriver(DriverRig().also { rig = it }.also(::fakeGatt))
            }
        val adapterGate = DriverHooks.gate
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                val allowed = adapterGate.allow(service, payload)
                if (service in NOTIFY_SERVICES) asked += service to payload.copyOf()
                if (service in NOTIFY_SERVICES && !allowed) denied += service
                allowed
            }
        notifications = GlassesNotifications(settings, SharedMemory(), { lines += it }, TestHooks.direct)
        notifications.attach(glasses, CoroutineScope(Dispatchers.Unconfined))
        intake = NotificationIntake(settings, "org.example.own", notifications.queue) { }
        PhoneNotificationListener.intake = intake
    }

    @AfterEach
    fun tearDown() {
        intake.close()
        notifications.close()
        PhoneNotificationListener.intake = null
        rig.g2.disconnect()
        DriverHooks.msgIdStore = null
        DeviceStore.apply("glasses", "fullyBooted", false)
        TestHooks.reset()
    }

    /** Both clients take every write; the right arm has its file characteristic; posted bodies run at once. */
    private fun fakeGatt(rig: DriverRig) {
        val write = listOf("writeCharacteristic(Landroid/bluetooth/BluetoothGattCharacteristic;)Z")
        listOf("leftGatt", "rightGatt").forEach { field ->
            rig.setField(field, FakeAndroid.of(BluetoothGatt::class.java, write) { _, _ -> true })
        }
        rig.setField("rightFileWriteChar", BluetoothGattCharacteristic(UUID.randomUUID(), PROPERTY, PERMISSION))
        rig.postInline()
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** The payload hex of each `0x04` frame without the magic varint of field 2. */
    private fun controls(): List<String> =
        asked.filter { it.first == CTRL }.map { (_, p) ->
            var end = MAGIC_AT
            while ((p[end].toInt() and CONTINUES) != 0) end++
            hex(p.copyOfRange(0, MAGIC_AT - 1) + p.copyOfRange(end + 1, p.size))
        }

    private fun connect() {
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
        rig.settle()
    }

    /** The driver waits 400 ms between its two control commands (CTRL, then the whitelist). */
    private fun awaitControls() {
        val until = System.currentTimeMillis() + WAIT_MS
        while (controls().size < 2 && System.currentTimeMillis() < until) Thread.sleep(POLL_MS)
        rig.settle()
    }

    private fun waitFor(prefix: String) {
        val until = System.currentTimeMillis() + WAIT_MS
        while (lines.none { it.startsWith(prefix) } && System.currentTimeMillis() < until) Thread.sleep(POLL_MS)
    }

    private fun on() {
        settings.set(SettingKeys.NOTIFICATION_APPS, listOf(SYNTHETIC_APP))
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
    }

    @Test
    fun `master on with fresh settings - the connect sends CTRL enable 1 auto 0 time 5 dnd 1, then whitelist off`() {
        on()
        connect()
        awaitControls()
        assertEquals(listOf("08011a080801100018052801", "080332020801"), controls())
        assertEquals(emptyList<Int>(), denied, "FrameGuard denied a control frame")
    }

    @Test
    fun `a post reaches the driver and the driver's delivery event comes back through the adapter's hooks`() {
        on()
        connect()
        postSynthetic("0|$SYNTHETIC_APP|7|null|10001")
        // the unit-test android.jar's org.json is a stub, so the driver's JSON build fails and the driver reports
        // the transfer failed: its delivery event drops the item with one fail line, no text, no retry
        waitFor("notif fail")
        rig.settle()
        assertEquals(1, lines.count { it.matches(Regex("notif fail msg_id=[0-9]+ reason=other")) }, "$lines")
        assertTrue(lines.none { "Synthetic" in it || "|" in it }, "$lines")
    }

    @Test
    fun `master off - connect, reconnect and a posted notification build no frame on 0x04, 0xC4 or 0xC5`() {
        settings.set(SettingKeys.NOTIFICATION_APPS, listOf(SYNTHETIC_APP))
        intake.sync()
        connect()
        DeviceStore.apply("glasses", "fullyBooted", false)
        rig.answerAuth()
        rig.settle()
        postSynthetic("0|$SYNTHETIC_APP|8|null|10001")
        rig.settle()
        assertEquals(emptyList<Int>(), asked.map { it.first })
        assertEquals(listOf("notif drop reason=master_off"), lines)
    }

    @Test
    fun `master on to off while connected sends exactly one CTRL with enable 0, then nothing`() {
        on()
        connect()
        awaitControls()
        asked.clear()
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        rig.settle()
        postSynthetic("0|$SYNTHETIC_APP|9|null|10001")
        rig.settle()
        assertEquals(listOf("08011a080800100018052801"), controls())
        assertEquals(listOf(CTRL), asked.map { it.first })
    }

    private companion object {
        private val NOTIFY_SERVICES = setOf(0x04, 0xC4, 0xC5)
        private const val CTRL = 0x04
        private const val PROPERTY = BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
        private const val PERMISSION = BluetoothGattCharacteristic.PERMISSION_WRITE
        private const val WAIT_MS = 10_000L
        private const val POLL_MS = 20L

        /** Field 1 is `08 0x`, the tag of field 2 (`10`) follows at 2, its varint value starts at 3. */
        private const val MAGIC_AT = 3
        private const val CONTINUES = 0x80
    }
}
