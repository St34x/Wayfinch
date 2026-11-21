// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.text.FakeTextDriver
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.glasses.text.TestHooks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The hold decode of T1.364 through the driver listener of [G2GlassesText] and the port's event flow: SAT-R1-R-01
 * (only the typed seam), SAT-R1-R-02 (sources), SAT-R1-R-08 (no ring identity in our log lines).
 */
class HoldDecodeTest {
    private lateinit var text: G2GlassesText
    private lateinit var port: G2GlassesPort
    private val seen = CopyOnWriteArrayList<GlassesEvent>()

    @BeforeEach
    fun build() {
        TestHooks.reset()
        text = G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver() }
        port = G2GlassesPort(text, CoroutineScope(Dispatchers.Unconfined))
        CoroutineScope(Dispatchers.Unconfined).launch { port.events.collect { seen += it } }
        seen.clear()
        TestHooks.logLines.clear()
    }

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun hooks() = checkNotNull(DriverHooks.listener)

    private fun sys(
        type: Int,
        source: Int?,
    ) = hooks().sysEvent(type, source, 0L)

    @Test
    fun `SAT-R1-R-02 event 9 from source 1, 2, 3 is one LongPress with its arm`() {
        sys(9, 1)
        sys(9, 2)
        sys(9, 3)
        val arms = listOf(Arm.TEMPLE_1, Arm.RING, Arm.TEMPLE_3)
        assertEquals(arms.map { GlassesEvent.LongPress(it) }, seen.toList())
        assertEquals(listOf(1, 2, 3), Arm.entries.map { it.source })
        assertEquals(emptyList<String>(), TestHooks.logLines.toList(), "SAT-R1-R-08: a hold logs nothing of ours")
    }

    @Test
    fun `SAT-R1-R-02 event 9 from no known source is no event and one content-free line each`() {
        val bad = listOf(null, 0, 4, 255, -1, Int.MIN_VALUE, Int.MAX_VALUE)
        bad.forEach { sys(9, it) }
        assertEquals(emptyList<GlassesEvent>(), seen.toList())
        assertEquals(List(bad.size) { EventMapping.HOLD_DROPPED }, TestHooks.logLines.toList())
        assertTrue(EventMapping.HOLD_DROPPED.none { it.isDigit() }, "SAT-R1-R-08: no source, address or hex")
    }

    @Test
    fun `event 10 and every other type from any source give nothing and no line`() {
        for (source in listOf(null, 0, 1, 2, 3, 4)) {
            for (type in listOf(10, 11, 0, -9, Int.MAX_VALUE)) sys(type, source)
        }
        assertEquals(emptyList<GlassesEvent>(), seen.toList())
        assertEquals(emptyList<String>(), TestHooks.logLines.toList())
    }

    @Test
    fun `SAT-R1-R-01 no log text gives an event, the typed seam does`() {
        val lines =
            listOf(
                "G2: Discovered: G2: unknown event type: {1=9, 2=2} but no SN in mfg data",
                "G2: Discovered: G2: unknown event type: {1=9, 2=2} (SN: x) mfgData[0]: none",
                "G2: Connecting to LEFT: G2: unknown event type: {1=9, 2=2}",
                "G2: Discovered: x\nG2: unknown event type: {1=9, 2=2}",
                " G2: unknown event type: {1=9, 2=2}",
                "G2: unknown event type: {1=9, 2=2} trailing",
                "G2: unknown event type: {1=9, 2=2}",
                "G2: no gesture mapping for ABNORMAL_EXIT {1=9, 2=2}",
                "G2: res: 08026A061A0408091002",
            )
        lines.forEach { hooks().log(it) }
        assertEquals(emptyList<GlassesEvent>(), seen.toList())
        sys(9, 2)
        assertEquals(listOf(GlassesEvent.LongPress(Arm.RING)), seen.toList(), "control")
    }

    @Test
    fun `a gesture name never decodes to a hold, after release the seam reaches nothing`() {
        listOf("long_press", "hold", "9").forEach { hooks().touch("G2", it, 0L, 2) }
        assertEquals(emptyList<GlassesEvent>(), seen.toList())
        val listener = hooks()
        port.release()
        seen.clear()
        listener.sysEvent(9, 1, 0L)
        assertEquals(emptyList<GlassesEvent>(), seen.toList())
    }
}
