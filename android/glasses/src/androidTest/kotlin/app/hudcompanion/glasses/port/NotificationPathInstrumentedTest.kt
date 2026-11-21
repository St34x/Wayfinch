// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.NativeNotificationConfig
import app.hudcompanion.g2driver.sgcs.G2
import app.hudcompanion.glasses.gate.FrameGuard
import app.hudcompanion.notifications.NotificationIntake
import app.hudcompanion.notifications.PhoneNotificationListener
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.jvm.functions.Function3

/** Settings kept in a map, safe for the driver's threads. */
private class DeviceMemory : SettingsStorage {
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
 * The notification path on the API 36 emulator with the manifest as written: the system binds the app's listener
 * (`cmd notification allow_listener`), a synthetic notification posted by the shell (`cmd notification post`) goes
 * through the listener, the intake, the send queue and [GlassesNotifications] into the vendored driver's real file
 * transfer (its org.json JSON, its START, DATA and RESULT_CHECK, its packet builder with the installed gate =
 * [FrameGuard]). The fake GATT is the driver's file transport: every packet the builder makes is taken and the fake
 * glasses ack each phase; the driver's own delivery event releases the queue. The controls of a connect are recorded
 * only here (a bare `BluetoothGatt` cannot write on a device; the JVM fake-GATT test sends them). Master off: the
 * component is disabled and zero frames are built.
 */
class NotificationPathInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val component = ComponentName(context, PhoneNotificationListener.NAME)
    private val settings = SettingsStore(DeviceMemory(), { })
    private val lines = CopyOnWriteArrayList<String>()
    private val frames = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
    private val denied = CopyOnWriteArrayList<Int>()
    private val configs = CopyOnWriteArrayList<NativeNotificationConfig>()
    private val guard = FrameGuard()
    private val g2 = G2()
    private lateinit var files: Any
    private lateinit var notifications: GlassesNotifications
    private lateinit var intake: NotificationIntake

    /** The driver as the path sees it: the controls recorded, each item into the driver's own file transfer. */
    private inner class FileWriter : NotificationWriter {
        override fun configure(config: NativeNotificationConfig) {
            configs += config
        }

        override fun send(notification: Map<String, Any>) {
            thread { push(notification) }
        }
    }

    @Before
    fun setUp() {
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                val allowed = guard.decide(service, payload).allowed
                if (service in NOTIFY_SERVICES) {
                    if (allowed) frames += service to payload.copyOf() else denied += service
                }
                allowed
            }
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = this@NotificationPathInstrumentedTest.context

                override fun typed(
                    type: String,
                    body: Map<String, Any>,
                ) {
                    if (type != DELIVERY) return
                    val key = body["notificationId"] as? String ?: return
                    val status = (body["status"] as? String).orEmpty()
                    notifications.delivered(key, status, (body["reason"] as? String).orEmpty())
                }
            }
        installFakeTransport()
        notifications = GlassesNotifications(settings, DeviceMemory(), { lines += it }, context.mainExecutor)
        notifications.attach(FileWriter()) { true }
        intake =
            NotificationIntake(settings, context.packageName, notifications.queue) {
                PhoneNotificationListener.setEnabled(context, it)
            }
        PhoneNotificationListener.intake = intake
        settings.set(SettingKeys.NOTIFICATION_APPS, listOf(SHELL))
        shell("cmd notification allow_listener ${component.flattenToString()}")
    }

    @After
    fun tearDown() {
        shell("cmd notification disallow_listener ${component.flattenToString()}")
        PhoneNotificationListener.setEnabled(context, false)
        PhoneNotificationListener.intake = null
        intake.close()
        notifications.close()
        DriverHooks.listener = null
        DriverHooks.gate = DriverHooks.FrameGate { _, _ -> false }
        DriverHooks.msgIdStore = null
    }

    private fun shell(command: String): String {
        val out = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(out).bufferedReader().use { it.readText() }
    }

    /** The driver's `notificationFiles` becomes the same `EvenFileService` over the fake GATT transport. */
    private fun installFakeTransport() {
        val builder =
            G2::class.java
                .getDeclaredField("sendManager")
                .apply { isAccessible = true }
                .get(g2)
        val build =
            builder.javaClass
                .getDeclaredMethod("buildPackets", BYTE, ByteArray::class.java, BOOLEAN)
                .apply { isAccessible = true }
        val send: suspend (Byte, ByteArray) -> Unit = { service, payload ->
            val packets = build.invoke(builder, service, payload, false) as List<*>
            if (packets.isEmpty()) throw IOException("gate_deny") // the gate built no packet
            ack(service.toInt() and 0xFF, payload)
        }
        val type = Class.forName("app.hudcompanion.g2driver.sgcs.EvenFileService")
        files =
            type
                .getDeclaredConstructor(Long::class.javaPrimitiveType, Function3::class.java)
                .apply { isAccessible = true }
                .newInstance(ACK_TIMEOUT_MS, send)
        G2::class.java
            .getDeclaredField("notificationFiles")
            .apply { isAccessible = true }
            .set(g2, files)
    }

    /** The fake glasses' ack `[cid][0]` after each file phase (START, DATA with its JSON, RESULT_CHECK). */
    private fun ack(
        service: Int,
        payload: ByteArray,
    ) {
        val cid =
            when {
                service == FILE_CTRL && payload[0].toInt() == START -> START
                service == FILE_DATA -> DATA
                service == FILE_CTRL && payload[0].toInt() == RESULT -> RESULT
                else -> return
            }
        files.javaClass.getMethod("acceptAck", ByteArray::class.java).invoke(files, byteArrayOf(cid.toByte(), 0))
    }

    /** The driver's own push of one item (JSON, transfer, delivery event); a throw is its failed delivery. */
    @Suppress("TooGenericExceptionCaught") // reason: the driver's own session loop catches every Exception the same way
    private fun push(notification: Map<String, Any>) {
        val method =
            G2::class.java
                .getDeclaredMethod("pushNotificationToCentre", Map::class.java, Continuation::class.java)
                .apply { isAccessible = true }
        try {
            runBlocking { suspendCoroutineUninterceptedOrReturn<Any?> { method.invoke(g2, notification, it) } }
        } catch (e: Exception) {
            // the driver's loop turns a throw into a failed delivery event; so does this one
            val cause = (e as? InvocationTargetException)?.cause ?: e
            notifications.delivered(notification["notificationId"] as String, "failed", cause.message.orEmpty())
        }
    }

    private fun waitUntil(
        ms: Long,
        done: () -> Boolean,
    ): Boolean {
        val until = System.currentTimeMillis() + ms
        while (!done() && System.currentTimeMillis() < until) Thread.sleep(POLL_MS)
        return done()
    }

    private fun post() = shell("cmd notification post -t $TITLE $TAG $TEXT")

    @Test
    fun aSyntheticNotificationReachesTheFakeGattAsExactlyTheFileFramesFrameGuardAdmits() {
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
        shell("cmd notification allow_listener ${component.flattenToString()}") // again, now the component is on
        val state = context.packageManager.getComponentEnabledSetting(component)
        assertEquals("master on did not enable the listener", PackageManager.COMPONENT_ENABLED_STATE_ENABLED, state)
        var attempt = 0
        while (attempt++ < POST_ATTEMPTS && frames.isEmpty()) {
            Thread.sleep(BIND_WAIT_MS) // the system binds the listener after the component and the grant change
            post()
            waitUntil(POST_WAIT_MS) { frames.isNotEmpty() }
        }
        assertTrue("the listener never got the posted notification (not bound?)", frames.isNotEmpty())
        assertTrue("no delivery: $lines", waitUntil(SENT_WAIT_MS) { lines.any { it.startsWith("notif sent") } })
        val shape = frames.map { (service, payload) -> service to payload[0].toInt() }
        val transfer = listOf(FILE_CTRL to START, FILE_CTRL to DATA, FILE_DATA to '{'.code, FILE_CTRL to RESULT)
        val whole = shape.isNotEmpty() && shape.chunked(transfer.size).all { it == transfer }
        assertTrue("not whole transfers: $shape", whole)
        assertEquals("FrameGuard denied a frame", emptyList<Int>(), denied)
        assertEquals(START_BYTES, frames[0].second.size)
        val json = String(frames[2].second, Charsets.UTF_8)
        assertTrue(json, "\"title\":\"$TITLE\"" in json && "\"app_identifier\":\"$SHELL\"" in json)
        assertTrue(json, "\"message\":\"$TEXT\"" in json && "\"action\":0" in json)
        val fresh =
            NativeNotificationConfig(enabled = true, autoDisplay = false, durationSeconds = 5, doNotDisturb = true)
        assertEquals(listOf(fresh), configs)
        assertTrue("$lines", lines.none { TITLE in it || TEXT in it || SHELL in it })
    }

    @Test
    fun masterOffDisablesTheListenerAndBuildsZeroFrames() {
        intake.sync()
        val state = context.packageManager.getComponentEnabledSetting(component)
        assertEquals("master off left the listener on", PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state)
        repeat(POST_ATTEMPTS) {
            post()
            Thread.sleep(BIND_WAIT_MS)
        }
        Thread.sleep(POST_WAIT_MS)
        assertEquals(emptyList<Int>(), frames.map { it.first } + denied)
        assertEquals(emptyList<NativeNotificationConfig>(), configs)
        assertTrue("$lines", lines.none { it.startsWith("notif send") })
    }

    private companion object {
        private const val DELIVERY = "native_notification_delivery"
        private const val SHELL = "com.android.shell"
        private const val TITLE = "Synthetic_title"
        private const val TEXT = "Synthetic_text"
        private const val TAG = "nf4synthetic"
        private val NOTIFY_SERVICES = setOf(0x04, 0xC4, 0xC5)
        private const val FILE_CTRL = 0xC4
        private const val FILE_DATA = 0xC5
        private const val START = 0
        private const val DATA = 1
        private const val RESULT = 2
        private const val START_BYTES = 93
        private const val ACK_TIMEOUT_MS = 5_000L
        private const val POST_ATTEMPTS = 5
        private const val POST_WAIT_MS = 3_000L
        private const val BIND_WAIT_MS = 1_000L
        private const val SENT_WAIT_MS = 15_000L
        private const val POLL_MS = 50L
        private val BYTE: Class<*> = java.lang.Byte.TYPE
        private val BOOLEAN: Class<*> = java.lang.Boolean.TYPE
    }
}
