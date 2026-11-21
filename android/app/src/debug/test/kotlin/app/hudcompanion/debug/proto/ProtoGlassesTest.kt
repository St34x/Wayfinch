// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.GlassesTextState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.245 caller side of the glasses gates (task text of 2026-10-26): main thread, CONNECTING, one adapter, forget. */
class ProtoGlassesTest {
    private val rig = ProtoRig()

    @AfterEach
    fun close() = rig.close()

    @Test
    fun `every call on the glasses comes from the main thread`() {
        rig.controller.open()
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.fake.setState(GlassesTextState.CONNECTED)
        rig.link.status.value =
            rig.link.status.value
                .copy(connected = true)
        rig.link.answer("text")
        rig.await("showText") { rig.shown().isNotEmpty() }
        rig.controller.cancelGlasses()
        rig.controller.forgetGlasses()
        rig.await("forget") { rig.events.any { it.endsWith(":forget") } }
        val threads = rig.adapters.flatMap { it.threads }
        assertTrue(threads.size >= 4, "connect, showText, release, forget were recorded: $threads")
        assertEquals(setOf(MAIN_THREAD), threads.toSet())
    }

    @Test
    fun `CONNECTING offers Cancel which releases the adapter and builds a new one without a retry`() {
        rig.controller.open()
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.fake.setState(GlassesTextState.CONNECTING)
        rig.await("ui shows connecting") { rig.controller.ui.value.glasses == GlassesTextState.CONNECTING }
        rig.controller.cancelGlasses()
        rig.await("second adapter") { rig.adapters.size == 2 }
        val order = rig.events.filter { it.startsWith("build:") || it.endsWith(":release") }
        assertEquals(listOf("build:g0", "g0:release", "build:g1"), order, "release before the next build")
        rig.settle()
        assertEquals(
            1,
            rig.adapters[0]
                .inner.calls
                .count { it.kind.name == "CONNECT" },
        )
        assertEquals(
            0,
            rig.adapters[1]
                .inner.calls
                .count { it.kind.name == "CONNECT" },
            "no automatic retry",
        )
        assertEquals(GlassesTextState.DISCONNECTED, rig.controller.ui.value.glasses)
    }

    @Test
    fun `the state comes from GlassesText only and an old adapter's state is not mirrored`() {
        rig.controller.open()
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.fake.setState(GlassesTextState.ERROR)
        rig.await("error shown") { rig.controller.ui.value.glasses == GlassesTextState.ERROR }
        val old = rig.adapters[0]
        rig.controller.cancelGlasses()
        rig.await("second adapter") { rig.adapters.size == 2 }
        old.inner.setState(GlassesTextState.CONNECTED)
        rig.settle()
        assertEquals(GlassesTextState.DISCONNECTED, rig.controller.ui.value.glasses)
    }

    @Test
    fun `a failed forget is shown and never reported as success`() {
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.adapters[0].forgetResult = false
        rig.controller.forgetGlasses()
        rig.await("failure shown") { rig.controller.ui.value.forgetFailed }
        rig.adapters[0].forgetResult = true
        rig.controller.forgetGlasses()
        rig.await("failure cleared") { !rig.controller.ui.value.forgetFailed }
        assertFalse(rig.controller.ui.value.forgetFailed)
    }

    @Test
    fun `the GlassesLog implementation passes each line on unchanged and adds nothing`() {
        val seen = mutableListOf<String>()
        val log = ProtoGlassesLog { seen += it }
        val lines = listOf("G2: connect: <masked>", "DENY pin not stored", "msg: planted question text <address>")
        lines.forEach(log::line)
        assertEquals(lines, seen)
    }

    @Test
    fun `the default log keeps a bounded number of lines in memory only`() {
        val log = ProtoGlassesLog()
        repeat(ProtoGlassesLog.MAX_LINES + 10) { log.line("line $it") }
        val kept = ProtoGlassesLog.recent()
        assertEquals(ProtoGlassesLog.MAX_LINES, kept.size)
        assertEquals("line ${ProtoGlassesLog.MAX_LINES + 9}", kept.last())
    }
}
