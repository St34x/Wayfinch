// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import android.bluetooth.BluetoothGattCallback
import android.content.Context
import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.gate.FieldOne
import app.hudcompanion.glasses.page.Layouts.home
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
 * Content updates on the real driver over a fake GATT, its display scope on one thread as on the main looper: 1 000
 * random `setText`/`setImage` calls on a declared page put no shutdown, page create or rebuild on the wire (zero
 * `0xE0:{0,7,9}` decisions), with the mic intent off and on, and every image upload and text update on the wire
 * names a container the declaration made, with compress mode 0. Control: a relayout in the same rig does rebuild.
 */
class PageContentRunTest {
    private class Hub(
        val command: Int,
        val payload: ByteArray,
    )

    private val hub = CopyOnWriteArrayList<Hub>()
    private val display = Executors.newSingleThreadExecutor { Thread(it, "display-test") }
    private lateinit var rig: DriverRig

    @BeforeEach
    fun setUp() {
        TestHooks.reset()
        DeviceStore.apply(MIC_CATEGORY, MIC_KEY, false)
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = TestHooks.context

                override fun owns(callback: BluetoothGattCallback): Boolean = true
            }
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                val command = if (service == HUB) FieldOne.command(payload) else -1
                if (command >= 0) hub += Hub(command, payload)
                // The image fragment is about to be written: the glasses' success ACK for it.
                if (command == IMAGE_DATA) (rig.getField("pendingImgAck") as? CompletableDeferred<*>)?.let(::ackSuccess)
                true
            }
        rig = DriverRig()
        rig.setField("displayScope", CoroutineScope(display.asCoroutineDispatcher() + SupervisorJob()))
        rig.connect()
        rig.settle()
    }

    @AfterEach
    fun tearDown() {
        DeviceStore.apply(MIC_CATEGORY, MIC_KEY, false)
        rig.g2.disconnect()
        display.shutdownNow()
        TestHooks.reset()
    }

    /** The hub frames the driver sent while [block] ran, after the display thread went quiet. */
    private fun sent(block: () -> Unit): List<Hub> {
        val before = hub.size
        block()
        Thread.sleep(WAIT_MS)
        rig.settle()
        return hub.drop(before).filter { it.command != HEARTBEAT }
    }

    private fun containerIds(field: String): Set<Int> =
        display
            .submit<Set<Int>> {
                (rig.getField(field) as List<*>)
                    .map { c ->
                        checkNotNull(c)
                            .javaClass
                            .getDeclaredField("id")
                            .apply { isAccessible = true }
                            .getInt(c)
                    }.toSet()
            }.get()

    private fun updates(
        page: G2Page,
        count: Int,
    ) {
        val random = Random(count)
        repeat(count) { n ->
            if (random.nextBoolean()) {
                page.setText(home.texts.random(random).id, "n$n")
            } else {
                val tile = home.images.random(random)
                val (w, h) = tile.rect.width to tile.rect.height
                page.setImage(tile.id, PageImage(w, h, BooleanArray(w * h) { (it * 31 + n * 17) % 7 == 0 }))
            }
            if (n % PAUSE_EVERY == 0) Thread.sleep(PAUSE_MS)
        }
    }

    private fun checkWire(
        frames: List<Hub>,
        texts: Set<Int>,
        images: Set<Int>,
    ): List<String> = frames.mapNotNull { WireCheck.problem(it.command, it.payload, texts, images) }

    private fun updatesLeaveThePageUp(micOn: Boolean) {
        val page = G2Page(G2PageDriver(rig.g2))
        sent { assertEquals(PageOutcome.Sent, page.declare(home)) }
        val texts = containerIds("textContainers")
        val images = containerIds("imageContainers")
        assertEquals(home.texts.size to home.images.size, texts.size to images.size, "the declare built no page")
        DeviceStore.apply(MIC_CATEGORY, MIC_KEY, micOn)
        val frames = sent { updates(page, UPDATES) }
        val commands = frames.map { it.command }
        assertEquals(emptyList<Int>(), commands.filter { it in REBUILD }, "a content update rebuilt the page")
        assertTrue(AUDIO !in commands, "a content update touched the mic")
        assertTrue(IMAGE_DATA in commands, "no tile upload reached the wire: ${commands.toSet()}")
        assertTrue(TEXT_UPDATE in commands, "no text update reached the wire: ${commands.toSet()}")
        assertEquals(emptyList<String>(), checkWire(frames, texts, images))
    }

    @Test
    fun `1000 random updates on the declared page put no shutdown, create or rebuild on the wire`() =
        updatesLeaveThePageUp(false)

    @Test
    fun `1000 random updates with the mic intent on put no rebuild and no mic frame on the wire`() =
        updatesLeaveThePageUp(true)

    @Test
    fun `control - a relayout in the same rig does put a shutdown and a page create on the wire`() {
        val page = G2Page(G2PageDriver(rig.g2))
        sent { assertEquals(PageOutcome.Sent, page.declare(home)) }
        assertEquals(emptyList<Int>(), sent { updates(page, 50) }.map { it.command }.filter { it in REBUILD })
        val pop = TextBox("pop", rect(0, 248, 376, 40))
        val moved = home.copy(texts = home.texts.map { if (it.id == pop.id) pop else it })
        val relaid = sent { assertEquals(PageOutcome.Sent, page.relayout(moved)) }.map { it.command }
        assertTrue(SHUTDOWN in relaid && relaid.any { it in BUILD }, "the observer sees no rebuild: $relaid")
    }

    @Test
    fun `planted - a frame with container id 9, with compress mode 1 or for an undeclared text id is flagged`() {
        val texts = setOf(1, 2, 3)
        val images = setOf(4, 5)
        assertEquals(null, WireCheck.problem(IMAGE_DATA, image(4, 0), texts, images))
        assertTrue(WireCheck.problem(IMAGE_DATA, image(9, 0), texts, images) != null)
        assertTrue(WireCheck.problem(IMAGE_DATA, image(4, 1), texts, images) != null)
        assertTrue(WireCheck.problem(IMAGE_DATA, image(1, 0), texts, images) != null, "a text id is not a tile id")
        assertEquals(null, WireCheck.problem(TEXT_UPDATE, text(2), texts, images))
        assertTrue(WireCheck.problem(TEXT_UPDATE, text(9), texts, images) != null)
        assertTrue(WireCheck.problem(IMAGE_DATA, byteArrayOf(), texts, images) != null)
    }

    private fun image(
        id: Int,
        compress: Int,
    ): ByteArray = proto("updateImageRawDataMessage", id, "tile", 7, 4, compress, 0, 4, ByteArray(4))

    private fun text(id: Int): ByteArray = proto("updateTextMessage", id, 0, 1, "x")

    private fun proto(
        method: String,
        vararg args: Any?,
    ): ByteArray {
        val cls = Class.forName("app.hudcompanion.g2driver.sgcs.EvenHubProto")
        val instance = cls.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        val target = cls.declaredMethods.single { it.name == method }.apply { isAccessible = true }
        return target.invoke(instance, *args) as ByteArray
    }

    private companion object {
        const val HUB = 0xE0
        const val IMAGE_DATA = 3
        const val TEXT_UPDATE = 5
        const val SHUTDOWN = 9
        const val HEARTBEAT = 12
        const val AUDIO = 15
        val BUILD = setOf(0, 7)
        val REBUILD = BUILD + SHUTDOWN
        const val MIC_CATEGORY = "glasses"
        const val MIC_KEY = "micEnabled"
        const val WAIT_MS = 3_000L
        const val UPDATES = 1_000
        const val PAUSE_EVERY = 25
        const val PAUSE_MS = 4L
    }
}

/** Completes the driver's pending image ACK (a `CompletableDeferred<Boolean>`) with success. */
private fun ackSuccess(ack: CompletableDeferred<*>) {
    CompletableDeferred::class.java.getMethod("complete", Any::class.java).invoke(ack, true)
}
