// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.bluetooth.BluetoothGattCallback
import android.content.Context
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.sgcs.G2
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CopyOnWriteArrayList

/** The largest value of one byte, as a length, packet count or serial in the hostile-frame tests. */
internal const val MAX_BYTE = 255

/** Byte builders for glasses notifications: protobuf fields, EvenHub touch payloads and transport packets. */
internal object Wire {
    const val HUB = 0xE0
    private const val CRC_BYTES = 2
    private const val MAX_BODY = 255
    private const val HEADER = 0xAA.toByte()

    fun hex(text: String): ByteArray =
        text
            .replace(" ", "")
            .chunked(2)
            .map { it.toInt(16).toByte() }
            .toByteArray()

    fun varint(value: Long): ByteArray {
        val out = mutableListOf<Byte>()
        var rest = value
        while (rest.toULong() > 0x7FuL) {
            out += ((rest and 0x7F) or 0x80).toByte()
            rest = rest ushr 7
        }
        out += rest.toByte()
        return out.toByteArray()
    }

    fun lenField(
        field: Int,
        body: ByteArray,
    ): ByteArray = varint(((field shl 3) or 2).toLong()) + varint(body.size.toLong()) + body

    fun intField(
        field: Int,
        value: Long,
    ): ByteArray = varint((field shl 3).toLong()) + varint(value)

    /** An EvenHub OS_NOTIFY_EVENT_TO_APP payload whose SysEvent body is [sys]. */
    fun hub(sys: ByteArray): ByteArray = intField(1, 2) + lenField(13, lenField(3, sys))

    /** A click (type 0) from the right temple (source 2). */
    fun click(): ByteArray = hub(intField(1, 0) + intField(2, 2))

    /** One transport packet; the last one (serial == total) carries two CRC bytes the driver does not check. */
    @Suppress("LongParameterList") // the five header fields a hostile frame varies
    fun packet(
        payload: ByteArray,
        service: Int = HUB,
        total: Int = 1,
        serial: Int = 1,
        sync: Int = 1,
    ): ByteArray {
        val body = if (serial == total) payload + ByteArray(CRC_BYTES) else payload
        require(body.size <= MAX_BODY) { "a packet body is one length byte" }
        val head = byteArrayOf(HEADER, 0x21, sync.toByte(), body.size.toByte(), total.toByte(), serial.toByte())
        return head + service.toByte() + 0.toByte() + body
    }

    /** [payload] cut into packets of [chunk] payload bytes (at least one packet). */
    fun message(
        payload: ByteArray,
        chunk: Int,
        service: Int = HUB,
        sync: Int = 1,
    ): List<ByteArray> {
        val parts = payload.asList().chunked(chunk).ifEmpty { listOf(emptyList()) }
        return parts.mapIndexed { i, part ->
            packet(part.toByteArray(), service, parts.size, i + 1, sync)
        }
    }
}

/** The real `G2` driver: its posted notification body (`handleNotifyData`) and transport receiver, by reflection. */
internal class Notifier {
    val rig = DriverRig()
    private val handle =
        G2::class.java
            .getDeclaredMethod("handleNotifyData", ByteArray::class.java, String::class.java)
            .apply { isAccessible = true }
    private val receiver = checkNotNull(rig.getField("receiveManager"))
    private val handlePacket =
        receiver.javaClass
            .getDeclaredMethod("handlePacket", ByteArray::class.java, String::class.java)
            .apply { isAccessible = true }

    fun feed(
        frame: ByteArray,
        source: String = "R",
    ) = unwrap { handle.invoke(rig.g2, frame, source) }

    /** `G2ReceiveManager.handlePacket`: the service id and the whole payload, or null. */
    fun packet(frame: ByteArray): Pair<*, *>? = unwrap { handlePacket.invoke(receiver, frame, "R") as Pair<*, *>? }

    private inline fun <T> unwrap(call: () -> T): T =
        try {
            call()
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
}

/** Shared fixture of the hostile-frame tests: a recording host listener and the [Notifier] under test. */
open class DriverNotifyTestBase {
    internal val events = CopyOnWriteArrayList<String>()
    internal lateinit var notifier: Notifier

    @BeforeEach
    fun setUp() {
        TestHooks.reset()
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = TestHooks.context

                override fun owns(callback: BluetoothGattCallback): Boolean = true

                override fun touch(
                    model: String,
                    gesture: String,
                    timestamp: Long,
                    source: Int?,
                ) {
                    events += "touch $gesture $source"
                }

                override fun accel(
                    x: Float,
                    y: Float,
                    z: Float,
                    timestamp: Long,
                ) {
                    events += "accel"
                }

                override fun miniapp(packageName: String) {
                    events += "miniapp"
                }

                override fun pairFailure(error: String) {
                    events += "pairFailure"
                }

                override fun typed(
                    type: String,
                    body: Map<String, Any>,
                ) {
                    events += "typed $type"
                }
            }
        notifier = Notifier()
    }

    @AfterEach
    fun tearDown() = TestHooks.reset()

    internal fun touches() = events.filter { it.startsWith("touch ") }

    internal fun assertDropped(
        vararg frames: ByteArray,
        what: String,
    ) {
        for (frame in frames) notifier.feed(frame)
        assertEquals(emptyList<String>(), events.toList(), what)
    }
}
