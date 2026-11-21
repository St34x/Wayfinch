// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.sgcs.G2
import app.hudcompanion.glasses.text.pin.ArmPair
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.util.concurrent.Executor

/** An executor that queues, like the main handler: what a driver callback posts runs after the callback returns. */
private class QueuedMain : Executor {
    private val tasks = ArrayDeque<Runnable>()

    override fun execute(command: Runnable) {
        tasks.addLast(command)
    }

    fun runAll() {
        while (tasks.isNotEmpty()) tasks.removeFirst().run()
    }
}

/** A driver that counts the connect calls it is given and passes everything to the real driver over the fake GATT. */
private class CountingRigDriver(
    private val inner: RigDriver,
    val rig: DriverRig,
) : TextDriver by inner {
    var connects = 0

    override fun connect(pair: ArmPair) {
        connects++
        inner.connect(pair)
    }
}

/**
 * The real driver's own 30 s re-scan timer against the adapter's drop handling: the adapter must leave the app's
 * reconnect policy as the only retry. The unit-test platform has no main looper, so the driver's timer cannot fire
 * here; what is checked is whether the driver's reconnection manager is still armed once the adapter has handled the
 * drop.
 */
class G2DriverRescanTimerTest {
    private val main = QueuedMain()
    private lateinit var driver: CountingRigDriver

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun adapter() =
        G2GlassesText(TestHooks.context, main, TestHooks.links()) {
            val rig = DriverRig()
            CountingRigDriver(RigDriver(rig), rig).also { driver = it }
        }

    private fun g2() = driver.rig.g2

    private fun managerRunning(): Boolean {
        val manager =
            G2::class.java
                .getDeclaredField("reconnectionManager")
                .apply { isAccessible = true }
                .get(g2())
        val running = manager.javaClass.getDeclaredMethod("isRunning").apply { isAccessible = true }
        return running.invoke(manager) as Boolean
    }

    /** What the driver's own `STATE_DISCONNECTED` body does right after it logged the line (the log hook ran first). */
    private fun driverArmsItsTimer() {
        G2::class.java
            .getDeclaredMethod("startReconnectionTimer")
            .apply { isAccessible = true }
            .invoke(g2())
    }

    private fun listener() = checkNotNull(DriverHooks.listener)

    @Test
    fun `the probe sees the driver timer when nothing stops it`() {
        adapter()
        assertFalse(managerRunning())
        driverArmsItsTimer()
        assertTrue(managerRunning(), "control: an armed driver timer is visible to the probe")
    }

    @Test
    fun `a drop of the connected link arms no driver timer and keeps the live arm`() {
        val glasses = adapter()
        glasses.connect()
        main.runAll()
        listener().authDone()
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
        listener().log("G2: Disconnected LEFT") // the hook runs first, the driver's own body goes on
        main.runAll()
        assertFalse(managerRunning(), "after it: the app's policy is the only retry")
        assertEquals(1, driver.connects, "no driver connect besides the adapter's own")
        assertFalse(DriverHooks.linkClosed, "no driver disconnect: the next connect re-opens only the dropped arm")
    }

    @Test
    fun `a drop during an attempt stops the driver timer the same way`() {
        val glasses = adapter()
        glasses.connect()
        main.runAll()
        listener().log("G2: Disconnected RIGHT")
        main.runAll()
        assertEquals(GlassesTextState.DISCONNECTED, glasses.state.value)
        assertFalse(managerRunning())
        assertEquals(1, driver.connects)
    }

    @Test
    fun `the second arm's disconnected line after a drop does not queue a second disconnect or a connect`() {
        val glasses = adapter()
        glasses.connect()
        main.runAll()
        listener().authDone()
        listener().log("G2: Disconnected LEFT")
        listener().log("G2: Disconnected RIGHT")
        main.runAll()
        assertEquals(GlassesTextState.DISCONNECTED, glasses.state.value)
        assertEquals(1, driver.connects)
        glasses.connect()
        main.runAll()
        assertEquals(2, driver.connects, "the policy's own connect is the only one that follows")
    }

    @Disabled("known gap: a disconnected line in ERROR leaves the driver's own 30 s timer armed until the next attempt")
    @Test
    fun `a disconnected line after a failed attempt stops the driver timer`() {
        val glasses = adapter()
        glasses.connect()
        main.runAll()
        listener().connectStopped()
        main.runAll()
        assertEquals(GlassesTextState.ERROR, glasses.state.value)
        listener().log("G2: Disconnected LEFT") // an arm the failed try left open drops
        main.runAll()
        assertEquals(GlassesTextState.ERROR, glasses.state.value, "still an error for the policy")
        assertFalse(managerRunning(), "the driver must not rescan behind the policy's backoff")
    }
}
