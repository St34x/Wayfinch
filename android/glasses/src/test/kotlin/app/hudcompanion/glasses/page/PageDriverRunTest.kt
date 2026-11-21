// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import android.bluetooth.BluetoothGattCallback
import android.content.Context
import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.sgcs.SceneElement
import app.hudcompanion.g2driver.sgcs.SceneFrame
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

/**
 * `G2Page` over the real driver and a fake GATT, its display scope on one thread as on the main looper: a declare
 * builds the page with one create and no extra cycle (S41-I1: proven here on the real driver over a fake GATT link,
 * for text boxes; unverified on hardware), a relayout is one shutdown plus one create, no page frame ever carries a
 * mic frame while the mic intent is off, and a relayout that would make the driver evict a kept box is refused.
 * Image boxes run on the same driver: the test-only `android.graphics.Bitmap`, `BitmapFactory` and
 * `android.util.Base64` stand-ins let it convert the blank tile, and the gate answers each image fragment's ACK.
 */
class PageDriverRunTest {
    private val hubCommands = CopyOnWriteArrayList<Int>()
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
                val command = if (service == HUB) FieldOne.command(payload) else null
                command?.let { hubCommands += it }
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

    /** The hub commands the driver sent while [block] ran, after the display thread went quiet. */
    private fun sent(block: () -> Unit): List<Int> {
        val before = hubCommands.size
        block()
        Thread.sleep(WAIT_MS)
        rig.settle()
        return hubCommands.drop(before).filter { it != HEARTBEAT }
    }

    private val layout =
        PageLayout(
            listOf(
                TextBox("dots", rect(0, 0, 376, 40)),
                TextBox("card", rect(0, 40, 376, 200)),
                TextBox("pop", rect(0, 199, 376, 89)),
            ),
        )

    @Test
    fun `declare is one page build, relayout one shutdown and one build, and no mic frame`() {
        val page = G2Page(G2PageDriver(rig.g2))
        val declared = sent { assertEquals(PageOutcome.Sent, page.declare(layout)) }
        assertEquals(1, declared.count { it in BUILD }, "declare: $declared")
        assertTrue(declared.count { it == SHUTDOWN } <= 1, "declare: $declared")
        val pop = TextBox("pop", rect(0, 248, 376, 40))
        val moved = layout.copy(texts = layout.texts.map { if (it.id == pop.id) pop else it })
        val relaid = sent { assertEquals(PageOutcome.Sent, page.relayout(moved)) }
        assertEquals(1, relaid.count { it == SHUTDOWN }, "relayout: $relaid")
        assertEquals(1, relaid.count { it in BUILD }, "relayout: $relaid")
        val same = sent { assertEquals(PageOutcome.Unchanged, page.relayout(moved)) }
        assertEquals(emptyList<Int>(), same)
        assertTrue(AUDIO !in hubCommands, "a page frame armed the mic: $hubCommands")
    }

    @Test
    fun `with the mic intent on, the real page driver refuses and the driver sends nothing`() {
        val page = G2Page(G2PageDriver(rig.g2))
        DeviceStore.apply(MIC_CATEGORY, MIC_KEY, true)
        val none = sent { assertEquals(PageOutcome.Refused(Refusal.MIC_ON), page.declare(layout)) }
        assertEquals(emptyList<Int>(), none.filter { it in BUILD || it == SHUTDOWN || it == AUDIO })
        DeviceStore.apply(MIC_CATEGORY, MIC_KEY, false)
        val built = sent { assertEquals(PageOutcome.Sent, page.declare(layout)) }
        assertEquals(1, built.count { it in BUILD }, "$built")
    }

    /** Six text boxes, the face drawn as text: the `dotmatrix` style before its switch to `oneline`. */
    private val dotmatrix =
        PageLayout(
            listOf(
                TextBox("top", rect(32, 24, 160, 40)),
                TextBox("hh", rect(32, 64, 160, 80)),
                TextBox("mm", rect(32, 144, 160, 80)),
                TextBox("bottom", rect(32, 224, 160, 40)),
                TextBox("dots", rect(196, 99, 20, 89)),
                TextBox("card", rect(220, 24, 324, 240)),
            ),
        )
    private val time = TextBox("time", rect(32, 96, 160, 48))
    private val kept = dotmatrix.texts.filter { it.id != "hh" && it.id != "mm" }
    private val oneline = PageLayout(kept + time)

    /** The same face as four image tiles (the pool's size), and its `oneline` switch: drop `hh`, `mm`, add `time`. */
    private val tiles = PageLayout(emptyList(), dotmatrix.texts.take(4).map { ImageBox(it.id, it.rect) })
    private val keptTiles = tiles.images.filter { it.id != "hh" && it.id != "mm" }
    private val timeTile = ImageBox(time.id, time.rect)
    private val onelineTiles = PageLayout(emptyList(), keptTiles + timeTile)

    /** The page box ids the driver holds a container for in its map [field], read on its display thread. */
    private fun driverIds(field: String = TEXTS): Set<String> =
        display
            .submit<Set<String>> {
                (rig.getField(field) as Map<*, *>).keys.mapTo(HashSet()) { it.toString() }
            }.get()

    @Test
    fun `control - the one-step style switch handed to the driver evicts a kept box`() {
        val page = G2Page(G2PageDriver(rig.g2))
        sent { assertEquals(PageOutcome.Sent, page.declare(dotmatrix)) }
        assertEquals(dotmatrix.texts.map { it.id }.toSet(), driverIds())
        val elements =
            kept.map { scene(it.id, "text", it.rect, "unchanged") } + scene(time.id, "text", time.rect, "added")
        sent { rig.g2.applySceneFrame(SceneFrame("page", 2, false, elements, listOf("hh", "mm"))) }
        val held = driverIds()
        assertTrue("top" !in held && "time" in held, "the driver kept every box, the refusal tests nothing: $held")
    }

    @Test
    fun `six text boxes - the one-step style switch is refused with nothing sent, drop then add keeps every box`() {
        val page = G2Page(G2PageDriver(rig.g2))
        sent { assertEquals(PageOutcome.Sent, page.declare(dotmatrix)) }
        val refused = sent { assertEquals(PageOutcome.Refused(Refusal.POOL_FULL), page.relayout(oneline)) }
        assertEquals(emptyList<Int>(), refused)
        assertEquals(dotmatrix, page.layout)
        sent { assertEquals(PageOutcome.Sent, page.relayout(PageLayout(kept))) }
        sent { assertEquals(PageOutcome.Sent, page.relayout(oneline)) }
        assertEquals(oneline.texts.map { it.id }.toSet(), driverIds())
        assertEquals(oneline, page.layout)
    }

    @Test
    fun `control - four image tiles, the one-step switch is refused, handed to the driver it evicts the top tile`() {
        val page = G2Page(G2PageDriver(rig.g2))
        sent { assertEquals(PageOutcome.Sent, page.declare(tiles)) }
        assertEquals(tiles.images.map { it.id }.toSet(), driverIds(IMAGES), "the driver converted no tile")
        val refused = sent { assertEquals(PageOutcome.Refused(Refusal.POOL_FULL), page.relayout(onelineTiles)) }
        assertEquals(emptyList<Int>(), refused)
        val elements =
            keptTiles.map { scene(it.id, "image", it.rect, "unchanged") } +
                scene(timeTile.id, "image", time.rect, "added")
        sent { rig.g2.applySceneFrame(SceneFrame("page", 2, false, elements, listOf("hh", "mm"))) }
        val held = driverIds(IMAGES)
        assertTrue("top" !in held && "time" in held, "no live tile was evicted, the next test proves nothing: $held")
    }

    @Test
    fun `four image tiles - drop two, then add one, the driver evicts a dropped tile and keeps the top tile`() {
        val page = G2Page(G2PageDriver(rig.g2))
        sent { assertEquals(PageOutcome.Sent, page.declare(tiles)) }
        assertEquals(tiles.images.map { it.id }.toSet(), driverIds(IMAGES), "the driver converted no tile")
        val dropped = sent { assertEquals(PageOutcome.Sent, page.relayout(PageLayout(emptyList(), keptTiles))) }
        // The drop alone would leave the page down with its two blanked containers still listed; G2Page re-sends the
        // kept tiles in the same frame (T1.90), so the driver shuts down and creates the page once.
        assertEquals(1, dropped.count { it in BUILD }, "the drop did not bring the page back: $dropped")
        sent { assertEquals(PageOutcome.Sent, page.relayout(onelineTiles)) }
        assertEquals(setOf("top", "bottom", "time"), driverIds(IMAGES))
        assertEquals(onelineTiles, page.layout)
    }

    private companion object {
        const val HUB = 0xE0
        const val SHUTDOWN = 9
        const val IMAGE_DATA = 3
        const val HEARTBEAT = 12
        const val AUDIO = 15
        val BUILD = setOf(0, 7)
        const val MIC_CATEGORY = "glasses"
        const val MIC_KEY = "micEnabled"
        const val WAIT_MS = 2_000L
        const val TEXTS = "sceneTextByElement"
        const val IMAGES = "sceneImageByElement"
    }
}

/** A scene element as `G2Page` builds it: blank text for a text box, the blank tile for an image box. */
private fun scene(
    id: String,
    type: String,
    r: PageRect,
    change: String,
): SceneElement {
    val text = "\u200B".takeIf { type == "text" }
    val data = BLANK_TILE_BASE64.takeIf { type == "image" }
    return SceneElement(id, type, r.x, r.y, r.width, r.height, text, data, 0, 0, change, "")
}

/** Completes the driver's pending image ACK (a `CompletableDeferred<Boolean>`) with success. */
private fun ackSuccess(ack: CompletableDeferred<*>) {
    CompletableDeferred::class.java.getMethod("complete", Any::class.java).invoke(ack, true)
}
