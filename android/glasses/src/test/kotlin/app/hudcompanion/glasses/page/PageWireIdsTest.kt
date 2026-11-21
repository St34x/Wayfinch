// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import android.bluetooth.BluetoothGattCallback
import android.content.Context
import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.gate.FieldOne
import app.hudcompanion.glasses.page.Layouts.rect
import app.hudcompanion.glasses.text.DriverRig
import app.hudcompanion.glasses.text.TestHooks
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * Over 1 000 random updates on the real driver over the fake GATT, every image fragment (`0xE0:3`) and every text
 * update (`0xE0:5`) names a container of the declaration and an image fragment carries compress mode 0; no frame is a
 * shutdown or page create (`0xE0:{0,7,9}`). The inner message is decoded here by a reader of its own, written from the
 * driver's field numbers (image: outer field 5, inner 1 = id, 5 = compress mode; text: outer 9, inner 1 = id).
 */
class PageWireIdsTest {
    private class Frame(
        val command: Int,
        val payload: ByteArray,
    )

    private val wire = CopyOnWriteArrayList<Frame>()
    private val display = Executors.newSingleThreadExecutor { Thread(it, "display-qa") }
    private lateinit var rig: DriverRig

    private val tileA = ImageBox("ta", rect(376, 0, 200, 61))
    private val tileB = ImageBox("tb", rect(376, 100, 99, 33))
    private val one = TextBox("one", rect(0, 0, 376, 40))
    private val two = TextBox("two", rect(0, 100, 370, 100), borderWidth = 2)
    private val layout = PageLayout(listOf(one, two), listOf(tileA, tileB))

    @BeforeEach
    fun setUp() {
        TestHooks.reset()
        DeviceStore.apply("glasses", "micEnabled", false)
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = TestHooks.context

                override fun owns(callback: BluetoothGattCallback): Boolean = true
            }
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                val command = if (service == 0xE0) FieldOne.command(payload) else -1
                if (command >= 0) wire += Frame(command, payload)
                if (command == 3) (rig.getField("pendingImgAck") as? CompletableDeferred<*>)?.let(::ack)
                true
            }
        rig = DriverRig()
        rig.setField("displayScope", CoroutineScope(display.asCoroutineDispatcher() + SupervisorJob()))
        rig.connect()
        rig.settle()
    }

    @AfterEach
    fun tearDown() {
        DeviceStore.apply("glasses", "micEnabled", false)
        rig.g2.disconnect()
        display.shutdownNow()
        TestHooks.reset()
    }

    private fun ids(field: String): Set<Int> =
        display
            .submit<Set<Int>> {
                (rig.getField(field) as List<*>)
                    .map { c -> idOf(checkNotNull(c)) }
                    .toSet()
            }.get()

    private fun idOf(container: Any): Int =
        container.javaClass
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .getInt(container)

    private fun framesDuring(block: () -> Unit): List<Frame> {
        val before = wire.size
        block()
        Thread.sleep(3_000)
        rig.settle()
        return wire.drop(before).filter { it.command != 12 }
    }

    /** A protobuf reader of ours: field number to a varint (Long) or the bytes of a length-delimited field. */
    private class ProtoReader(
        private val bytes: ByteArray,
    ) {
        private var at = 0

        private fun varint(): Long {
            var value = 0L
            var shift = 0
            while (at < bytes.size) {
                val b = bytes[at++].toInt() and 0xFF
                value = value or ((b and 0x7F).toLong() shl shift)
                if (b < 0x80) break
                shift += 7
            }
            return value
        }

        private fun lengthDelimited(): ByteArray {
            val size = varint().toInt()
            return bytes.copyOfRange(at, minOf(bytes.size, at + size)).also { at += size }
        }

        fun fields(): Map<Int, Any> {
            val out = LinkedHashMap<Int, Any>()
            while (at < bytes.size) {
                val tag = varint()
                val value = value((tag and 7).toInt())
                if (value === STOP) at = bytes.size
                if (value != null && value !== STOP) out.putIfAbsent((tag shr 3).toInt(), value)
            }
            return out
        }

        /** The field value of [wire]; null for a fixed-width field that is skipped, STOP for an unknown wire type. */
        private fun value(wire: Int): Any? =
            when (wire) {
                0 -> varint()
                2 -> lengthDelimited()
                1 -> null.also { at += 8 }
                5 -> null.also { at += 4 }
                else -> STOP
            }
    }

    private fun fields(bytes: ByteArray): Map<Int, Any> = ProtoReader(bytes).fields()

    private fun inner(
        frame: Frame,
        field: Int,
    ): Map<Int, Any> = fields(fields(frame.payload)[field] as? ByteArray ?: ByteArray(0))

    /** Null when the frame is a content frame naming a declared container with compress mode 0. */
    private fun problem(
        frame: Frame,
        texts: Set<Int>,
        images: Set<Int>,
    ): String? =
        when (frame.command) {
            IMAGE_FRAME -> imageProblem(inner(frame, 5), images)
            TEXT_FRAME -> textProblem(inner(frame, 9), texts)
            else -> "not a content frame: ${frame.command}"
        }

    private fun textProblem(
        message: Map<Int, Any>,
        texts: Set<Int>,
    ): String? {
        val id = (message[1] as? Long)?.toInt()
        return "text update for container $id".takeIf { id !in texts }
    }

    private fun imageProblem(
        message: Map<Int, Any>,
        images: Set<Int>,
    ): String? {
        val id = (message[1] as? Long)?.toInt()
        val compress = message[5] as? Long ?: 0L
        return if (id !in images) "image fragment for container $id" else "compress $compress".takeIf { compress != 0L }
    }

    @Test
    fun `1000 random updates on odd sized boxes keep to declared containers and compress mode 0`() {
        val page = G2Page(G2PageDriver(rig.g2))
        framesDuring { assertEquals(PageOutcome.Sent, page.declare(layout)) }
        val texts = ids("textContainers")
        val images = ids("imageContainers")
        assertEquals(2 to 2, texts.size to images.size, "the declare built the page")
        val random = Random(903)
        val small = BooleanArray(25)
        val frames =
            framesDuring {
                repeat(1_000) { n ->
                    when (random.nextInt(4)) {
                        0 -> page.setText(listOf("one", "two", "nope").random(random), "n$n")
                        1 -> page.setImage("ta", PageImage(200, 61, BooleanArray(200 * 61) { (it + n) % 3 == 0 }))
                        2 -> page.setImage("tb", PageImage(99, 33, BooleanArray(99 * 33) { (it * n) % 5 == 0 }))
                        else -> page.setImage(listOf("ta", "tb", "one").random(random), PageImage(5, 5, small))
                    }
                    if (n % 25 == 0) Thread.sleep(4)
                }
            }
        val commands = frames.map { it.command }
        val rebuilds = commands.filter { it == 0 || it == 7 || it == 9 }
        assertEquals(emptyList<Int>(), rebuilds, "rebuild/shutdown/create on the wire")
        assertTrue(3 in commands && 5 in commands, "no content reached the wire: ${commands.toSet()}")
        assertEquals(emptyList<String>(), frames.mapNotNull { problem(it, texts, images) })
    }

    @Test
    fun `planted - a frame for container 9 or with compress mode 1 is flagged by the reader`() {
        val image = { id: Int, compress: Int -> frame(IMAGE_FRAME, 5, message(id, compress)) }
        assertEquals(null, problem(image(1, 0), setOf(1), setOf(1)))
        assertTrue(problem(image(9, 0), setOf(1), setOf(1)) != null)
        assertTrue(problem(image(1, 1), setOf(1), setOf(1)) != null)
        assertTrue(problem(frame(TEXT_FRAME, 9, message(9, 0)), setOf(1), setOf(1)) != null)
        assertTrue(problem(frame(7, 3, message(1, 0)), setOf(1), setOf(1)) != null)
    }

    private fun message(
        id: Int,
        compress: Int,
    ): ByteArray = byteArrayOf(0x08, id.toByte(), 0x28, compress.toByte())

    private fun frame(
        command: Int,
        field: Int,
        message: ByteArray,
    ): Frame {
        val head = byteArrayOf(0x08, command.toByte(), ((field shl 3) or 2).toByte(), message.size.toByte())
        return Frame(command, head + message)
    }

    private companion object {
        const val IMAGE_FRAME = 3
        const val TEXT_FRAME = 5
        val STOP = Any()
    }
}

private fun ack(deferred: CompletableDeferred<*>) {
    CompletableDeferred::class.java.getMethod("complete", Any::class.java).invoke(deferred, true)
}
