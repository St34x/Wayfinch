// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.GattConnect
import app.hudcompanion.glasses.gate.FieldOne
import app.hudcompanion.glasses.text.log.GlassesLog
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * d8 on the real driver (T1.324 B1): after `PIN_NOT_STORED` no frame is written and nothing connects again. The real
 * `G2` over the fake GATT of [DriverRig]; the pin store refuses every write.
 */
class PinWriteFailClosedTest {
    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private lateinit var rig: DriverRig

    @Volatile private var failed = false

    /** (service id, field-1 command, verdict) of every frame the driver asked the gate after `PIN_NOT_STORED`. */
    private val after = CopyOnWriteArrayList<Triple<Int, Int, Boolean>>()

    private fun glasses(): G2GlassesText {
        val pins = MemoryPins().apply { refuses = true }
        val log =
            GlassesLog { line ->
                TestHooks.logLines += line
                if (line == G2GlassesText.PIN_NOT_STORED) failed = true
            }
        val glasses =
            G2GlassesText(TestHooks.context, TestHooks.direct, Links(pins, log)) {
                RigDriver(DriverRig().also { rig = it })
            }
        val gate = DriverHooks.gate
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                val allowed = gate.allow(service, payload)
                if (failed) after += Triple(service, FieldOne.command(payload), allowed)
                allowed
            }
        return glasses
    }

    /** The driver's 5 s and 10 s heartbeat timers (the unit-test main handler never runs posted work). */
    private fun heartbeats() {
        // T1.450: a tick that fires while the driver still thinks the link is booted and our page is up (the
        // heartbeats skip otherwise), so the gate is asked
        app.hudcompanion.g2driver.DeviceStore
            .apply("glasses", "fullyBooted", true)
        rig.setField("pageCreated", true)
        app.hudcompanion.g2driver.LinkHooks.pageHeld = false // our page up: the screen taken
        listOf("sendDevSettingsHeartbeat", "sendEvenHubHeartbeat").forEach { name ->
            rig.g2.javaClass
                .getDeclaredMethod(name)
                .apply { isAccessible = true }
                .invoke(rig.g2)
        }
    }

    @Test
    fun `after PIN_NOT_STORED no frame passes, the link is closed, the driver is down and nothing reconnects`() {
        val glasses = glasses()
        glasses.connect()
        assertTrue(failed, "the pin write did not fail")
        heartbeats()
        rig.settle()
        DriverHooks.connectApiUsed = null
        // a reconnect scan result of the driver's timer
        rig.callbacks.forEach { GattConnect.connect(TestHooks.device, TestHooks.context, it) }
        glasses.connect()
        val pair = TestHooks.bondedPair
        val listener = checkNotNull(DriverHooks.listener)
        assertAll(
            { assertEquals(GlassesTextState.ERROR, glasses.state.value) },
            { assertTrue(after.isNotEmpty(), "the driver tried no frame after READY: the test proves nothing") },
            { assertEquals(emptyList<Triple<Int, Int, Boolean>>(), after.filter { it.third }, "frames let through") },
            { assertTrue(DriverHooks.linkClosed, "the link stayed open after the failed pin write") },
            { assertNull(rig.getField("leftGatt"), "the driver kept its left client") },
            { assertNull(rig.getField("rightGatt"), "the driver kept its right client") },
            { assertNull(DriverHooks.connectApiUsed, "a reconnect scan result reached connectGatt") },
            { assertFalse(listener.admits(pair.left) || listener.admits(pair.right), "the bonded pair is admitted") },
        )
    }
}
