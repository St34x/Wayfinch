// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.sgcs.G2
import app.hudcompanion.glasses.gate.FieldOne
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.port.G2GlassesPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/**
 * T1.451 (operator 2026-11-14: the vendor dashboard is the only idle screen): the real `G2` driver over a fake GATT,
 * behind the adapter's real gate and screen latch. A fake clock of 10 minutes after connect drives the driver's own
 * periodic sends (its `Handler` timers do not run on the JVM, so each tick calls the private send the timer would):
 * the hub heartbeat every 10 s, the base heartbeat every 5 s, plus the driver's own page recovery once a minute. No
 * page create, rebuild, image, text or hub heartbeat frame reaches the GATT; the base heartbeat does. An answer then
 * takes the screen, and the port's release gives it back (shutdown frame), after which the hub heartbeat stops again.
 */
class IdleFramesFakeGattTest {
    private lateinit var rig: DriverRig

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() {
        DeviceStore.apply("glasses", "fullyBooted", false)
        TestHooks.reset()
    }

    private fun call(name: String) {
        G2::class.java
            .getDeclaredMethod(name)
            .apply { isAccessible = true }
            .invoke(rig.g2)
    }

    private fun callSuspend(name: String) {
        val method = G2::class.java.getDeclaredMethod(name, kotlin.coroutines.Continuation::class.java)
        method.isAccessible = true
        runBlocking { suspendCoroutineUninterceptedOrReturn<Any?> { method.invoke(rig.g2, it) } }
    }

    /** [minutes] of the driver's timers on a fake clock, in 5 s steps. */
    private fun idle(minutes: Int) {
        for (second in 0 until minutes * SECONDS_PER_MINUTE step BASE_PERIOD_S) {
            call("sendDevSettingsHeartbeat")
            if (second % HUB_PERIOD_S == 0) call("sendEvenHubHeartbeat")
            if (second % SECONDS_PER_MINUTE == 0) callSuspend("rebuildState") // the dashboard-close recovery
        }
        rig.settle()
    }

    private fun spy(): List<Pair<Int, Int>> {
        val asked = CopyOnWriteArrayList<Pair<Int, Int>>()
        val gate = DriverHooks.gate
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                asked += service to FieldOne.command(payload)
                gate.allow(service, payload)
            }
        return asked
    }

    @Test
    fun `ten idle minutes after connect put no page, image, text or hub heartbeat frame on the GATT`() {
        val glasses =
            G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links(MemoryPins())) {
                RigDriver(DriverRig().also { rig = it })
            }
        val port = G2GlassesPort(glasses, CoroutineScope(Dispatchers.Unconfined))
        val asked = spy()
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
        DeviceStore.apply("glasses", "fullyBooted", true)
        idle(IDLE_MINUTES)
        val frames = rig.frames()
        assertTrue(HUB to CREATE in asked, "control: the driver's recovery did not try: $asked")
        assertFalse(HUB to HEARTBEAT in asked, "a page heartbeat was built while the screen is the firmware's")
        assertEquals(emptyList<Pair<Int, Int>>(), frames.filter { it.first == HUB }, "a hub frame at idle")
        assertTrue(frames.none { it.first in VENDOR_SETTINGS }, "a vendor settings write reached the GATT: $frames")
        assertTrue(frames.count { it == BASE to BASE_HEARTBEAT } >= IDLE_MINUTES * 12, "the link keep-alive: $frames")
        assertTrue(port.picture.value == null && glasses.picture.value == null, "no page of ours")

        glasses.showText("an answer")
        rig.settle()
        assertTrue(rig.frames().any { it.first == HUB }, "control: an answer takes the screen: ${rig.frames()}")
        assertEquals(PageOutcome.Sent, port.releaseScreen())
        rig.settle()
        assertEquals(HUB to SHUTDOWN, rig.frames().last { it.first == HUB }, "the release closes our page")
        // a count, not an index: frames() is the left arm's list then the right arm's, and since T1.450 the idle
        // keep-alive grows the left list, so an index taken before idle(1) no longer marks the frames sent after it
        val hubBefore = rig.frames().count { it.first == HUB }
        idle(1)
        val hub = rig.frames().filter { it.first == HUB }
        assertEquals(hubBefore, hub.size, "a hub frame after the release: $hub")
    }

    private companion object {
        const val HUB = 0xE0
        const val BASE = 0x80
        const val CREATE = 0
        const val SHUTDOWN = 9
        const val HEARTBEAT = 12
        const val BASE_HEARTBEAT = 14
        const val IDLE_MINUTES = 10
        const val SECONDS_PER_MINUTE = 60
        const val BASE_PERIOD_S = 5
        const val HUB_PERIOD_S = 10
        val VENDOR_SETTINGS = setOf(0x01, 0x07, 0x0C, 0x10, 0x0D)
    }
}
