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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** The hold decode over a grid of hostile raw values, and a hold sent to an adapter that lost the driver. */
class HoldDecodeEdgesTest {
    private val types =
        listOf(Int.MIN_VALUE, -10, -9, -1, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 255, 265, Int.MAX_VALUE)
    private val sources =
        listOf(null, Int.MIN_VALUE, -1, 0, 1, 2, 3, 4, 5, 255, 256, 257, 258, 259, 65538, Int.MAX_VALUE)
    private val seen = CopyOnWriteArrayList<GlassesEvent>()

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    @Test
    fun `only type 9 from source 1, 2 or 3 is a hold, over every type and source of the grid`() {
        for (type in types) {
            for (source in sources) {
                val got = EventMapping.sysEvent(type, source)
                val arm = Arm.entries.firstOrNull { it.source == source }
                if (type == 9 && arm != null) {
                    assertEquals(GlassesEvent.LongPress(arm), got, "type=$type source=$source")
                } else {
                    assertNull(got, "type=$type source=$source")
                }
            }
        }
    }

    @Test
    fun `the listener answers a line for a type 9 hold without an arm and for nothing else`() {
        val text = G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver() }
        val port = G2GlassesPort(text, CoroutineScope(Dispatchers.Unconfined))
        CoroutineScope(Dispatchers.Unconfined).launch { port.events.collect { seen += it } }
        val hooks = checkNotNull(DriverHooks.listener)
        TestHooks.logLines.clear()
        for (type in types) {
            for (source in sources) hooks.sysEvent(type, source, 0L)
        }
        val holds = sources.count { s -> Arm.entries.any { it.source == s } }
        assertEquals(holds, seen.size, "one LongPress per accepted source, none for the rest")
        assertEquals(sources.size - holds, TestHooks.logLines.size, "one fixed line per hold without an arm")
        assertEquals(setOf(EventMapping.HOLD_DROPPED), TestHooks.logLines.toSet())
        port.release()
    }

    @Test
    fun `a hold delivered to an adapter that another adapter replaced gives no event and no line`() {
        val old = G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver() }
        val oldPort = G2GlassesPort(old, CoroutineScope(Dispatchers.Unconfined))
        val oldSeen = CopyOnWriteArrayList<GlassesEvent>()
        CoroutineScope(Dispatchers.Unconfined).launch { oldPort.events.collect { oldSeen += it } }
        val oldHooks = checkNotNull(DriverHooks.listener)
        val fresh = G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver() }
        val freshPort = G2GlassesPort(fresh, CoroutineScope(Dispatchers.Unconfined))
        CoroutineScope(Dispatchers.Unconfined).launch { freshPort.events.collect { seen += it } }
        val freshHooks = checkNotNull(DriverHooks.listener)
        TestHooks.logLines.clear()

        oldHooks.sysEvent(9, 2, 0L)
        oldHooks.sysEvent(9, 4, 0L)
        assertEquals(emptyList<GlassesEvent>(), oldSeen.toList(), "the replaced adapter emits nothing")
        assertEquals(emptyList<GlassesEvent>(), seen.toList())
        assertEquals(emptyList<String>(), TestHooks.logLines.toList(), "and logs nothing")

        freshHooks.sysEvent(9, 2, 0L)
        assertEquals(listOf(GlassesEvent.LongPress(Arm.RING)), seen.toList(), "control: the owner decodes it")
        assertEquals(emptyList<GlassesEvent>(), oldSeen.toList())
        oldPort.release()
        freshPort.release()
    }
}
