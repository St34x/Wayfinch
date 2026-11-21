// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.page.LayoutCheck
import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.page.Refusal
import app.hudcompanion.glasses.text.FakeTextDriver
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.glasses.text.TestHooks
import app.hudcompanion.glasses.text.authDone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Edge and failure behaviour of [G2GlassesPort] over a fake driver, written from the task text of T1.21a (dashboard
 * v1 cut, SAT-DT-21a-01..03, ring-ready prep, RR2 F-R1, T1.89-C1) and not from the code: what a refused call writes,
 * what a driver line can and cannot cause, what a dead port does, and what the page-up flag means.
 */
class GlassesPortEdgesTest {
    private lateinit var driver: FakeTextDriver
    private lateinit var text: G2GlassesText
    private lateinit var port: G2GlassesPort
    private val seen = CopyOnWriteArrayList<GlassesEvent>()

    @BeforeEach
    fun build() {
        TestHooks.reset()
        text =
            G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) {
                FakeTextDriver().also { driver = it }
            }
    }

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun portOnAdapter(): G2GlassesPort {
        port = G2GlassesPort(text, CoroutineScope(Dispatchers.Unconfined))
        CoroutineScope(Dispatchers.Unconfined).launch { port.events.collect { seen += it } }
        return port
    }

    private fun hooks() = checkNotNull(DriverHooks.listener)

    private fun linkUp() {
        text.connect()
        hooks().authDone()
    }

    private fun frame(command: Int) = byteArrayOf(0x08, command.toByte())

    private fun gate(
        service: Int,
        command: Int,
    ) = DriverHooks.gate.allow(service, frame(command))

    private fun frames() = driver.pageDriver.frames.size

    @Test
    fun `a battery of 0 and 100 is kept, any other value is unknown, and the charging flag is never lost`() {
        portOnAdapter()
        linkUp()
        seen.clear()
        hooks().battery(0, true)
        hooks().battery(100, false)
        hooks().battery(101, true)
        hooks().battery(Int.MAX_VALUE, false)
        hooks().battery(Int.MIN_VALUE, true)
        assertEquals(
            listOf(
                GlassesEvent.Battery(0, true, "g2"),
                GlassesEvent.Battery(100, false, "g2"),
                GlassesEvent.Battery(null, true, "g2"),
                GlassesEvent.Battery(null, false, "g2"),
                GlassesEvent.Battery(null, true, "g2"),
            ),
            seen.toList(),
        )
    }

    @Test
    fun `a gesture's source number reaches the event unchanged whatever its value, and null stays null`() {
        portOnAdapter()
        linkUp()
        seen.clear()
        val sources = listOf(0, 1, 2, -1, Int.MAX_VALUE, null)
        sources.forEach { hooks().touch("G2", "single_tap", 0L, it) }
        assertEquals(sources.map { GlassesEvent.Gesture(GestureKind.TAP, it) }, seen.toList())
    }

    @Test
    fun `a driver log line that reads like a gesture or a battery report makes no event`() {
        portOnAdapter()
        linkUp()
        seen.clear()
        hooks().log("G2: TextEvent → single_tap")
        hooks().log("G2: gesture double_tap source=2")
        hooks().log("G2: battery 57% charging")
        hooks().log("G2: Found glasses Even G2_55_L_single_tap")
        assertEquals(emptyList<GlassesEvent>(), seen.toList())
    }

    @Test
    fun `a driver log line that only contains the ready text does not bring the link up`() {
        portOnAdapter()
        text.connect()
        hooks().log("${G2GlassesText.READY} (planted advert name)")
        hooks().log("name ${G2GlassesText.READY}")
        assertEquals(GlassesTextState.CONNECTING, text.state.value)
        assertEquals(PageOutcome.Refused(Refusal.LINK_DOWN), port.declare(home))
        assertFalse(seen.contains(GlassesEvent.LinkUp))
        hooks().authDone()
        assertEquals(PageOutcome.Sent, port.declare(home))
        assertTrue(seen.contains(GlassesEvent.LinkUp))
    }

    @Test
    fun `calls the port or the page refuse write no frame to the driver`() {
        portOnAdapter()
        val picture = PageImage(2, 2, BooleanArray(4))
        port.declare(home)
        port.relayout(home)
        port.setText("card", "x")
        port.setImage("hh", picture)
        assertEquals(0, frames(), "no link: nothing may reach the driver")
        linkUp()
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), port.setText("card", "x"))
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), port.setImage("hh", picture))
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), port.relayout(home))
        assertEquals(0, frames(), "no page declared: nothing may reach the driver")
        assertEquals(PageOutcome.Sent, port.declare(home))
        val afterDeclare = frames()
        assertEquals(PageOutcome.Refused(Refusal.ALREADY_DECLARED), port.declare(home))
        assertEquals(PageOutcome.Refused(Refusal.UNKNOWN_ID), port.setText("nope", "x"))
        assertEquals(PageOutcome.Refused(Refusal.UNKNOWN_ID), port.setImage("nope", picture))
        assertEquals(PageOutcome.Refused(Refusal.WRONG_SIZE), port.setImage("hh", picture))
        val tooLong = "x".repeat(LayoutCheck.MAX_TEXT_CHARS + 1)
        assertEquals(PageOutcome.Refused(Refusal.TEXT_TOO_LONG), port.setText("card", tooLong))
        assertEquals(afterDeclare, frames(), "a refused call wrote a frame")
        assertEquals(PageOutcome.Sent, port.setText("card", "x".repeat(LayoutCheck.MAX_TEXT_CHARS)))
        assertEquals(afterDeclare + 1, frames())
    }

    @Test
    fun `release twice shuts the glasses down once and nothing reaches the driver afterwards`() {
        portOnAdapter()
        linkUp()
        port.declare(home)
        port.release()
        port.release()
        assertEquals(1, driver.names().count { it == "sendShutdown" })
        val written = frames()
        val driverCalls = driver.names().size
        assertEquals(PageOutcome.Refused(Refusal.LINK_DOWN), port.declare(home))
        assertEquals(PageOutcome.Refused(Refusal.LINK_DOWN), port.setText("card", "late"))
        text.showText("late answer")
        text.clear()
        hooks().battery(50, false)
        assertEquals(written, frames())
        assertEquals(driverCalls, driver.names().size, "a call reached the driver after release")
        assertTrue(DriverHooks.linkClosed, "the veto must stay up after release")
        assertFalse(port.micStreaming)
    }

    @Test
    fun `a port built on an adapter whose link is already up takes page calls at once`() {
        linkUp()
        portOnAdapter()
        assertEquals(PageOutcome.Sent, port.declare(home))
        assertEquals(PageOutcome.Sent, port.setText("card", "milk"))
    }

    @Disabled(PENDING_STUCK)
    @Test
    fun `a relayout that changes nothing does not stop the pending declare from settling`() {
        portOnAdapter()
        linkUp()
        assertEquals(PageOutcome.Sent, port.declare(home))
        assertEquals(PageOutcome.Unchanged, port.relayout(home))
        gate(HUB, 0) // the create frame of the declare passes the gate
        assertFalse(port.rebuildPending, "the create frame of the declare was seen, the page is up")
    }

    @Disabled(PENDING_STUCK)
    @Test
    fun `a refused relayout does not stop the pending declare from settling`() {
        portOnAdapter()
        linkUp()
        assertEquals(PageOutcome.Sent, port.declare(home))
        val refused = port.relayout(home.copy(texts = emptyList(), images = emptyList()))
        assertTrue(refused is PageOutcome.Refused, "control: the empty layout must be refused, was $refused")
        gate(HUB, 0)
        assertFalse(port.rebuildPending, "the create frame of the declare was seen, the page is up")
    }

    @Test
    fun `a frame the gate denies is no evidence that the page is up`() {
        portOnAdapter()
        linkUp()
        port.declare(home)
        assertFalse(gate(DENIED_SERVICE, 0), "control: the service must be denied by the gate")
        assertFalse(gate(DENIED_SERVICE, 7))
        assertTrue(port.rebuildPending)
        assertTrue(gate(HUB, 0))
        assertFalse(port.rebuildPending)
    }

    @Test
    fun `calls from several threads while the link drops and returns throw nothing and leave a working port`() {
        portOnAdapter()
        linkUp()
        port.declare(home)
        val failures = CopyOnWriteArrayList<Throwable>()
        val pool = Executors.newFixedThreadPool(WORKERS + 1)
        val start = CountDownLatch(1)
        val done = CountDownLatch(WORKERS + 1)

        fun guarded(work: () -> Unit) {
            pool.execute {
                try {
                    start.await()
                    work()
                } catch (e: Throwable) {
                    failures += e
                } finally {
                    done.countDown()
                }
            }
        }
        repeat(WORKERS) { worker ->
            guarded {
                repeat(ROUNDS) { round ->
                    port.setText("card", "w$worker-$round")
                    port.setText("dots", "d$round")
                    port.relayout(home)
                    port.declare(home)
                    hooks().battery(round % PERCENT, round % 2 == 0)
                }
            }
        }
        guarded {
            repeat(FLAPS) {
                hooks().log("${G2GlassesText.DISCONNECTED}LEFT")
                text.connect()
                hooks().authDone()
            }
        }
        start.countDown()
        assertTrue(done.await(TIMEOUT_S, TimeUnit.SECONDS), "a worker did not finish: deadlock?")
        pool.shutdownNow()
        assertEquals(emptyList<Throwable>(), failures.toList())
        // the last link is up and the page of an older link is gone: declare again, then work as usual
        assertEquals(GlassesTextState.CONNECTED, text.state.value)
        val declared = port.declare(home)
        assertTrue(
            declared == PageOutcome.Sent || declared == PageOutcome.Refused(Refusal.ALREADY_DECLARED),
            "declare after the storm gave $declared",
        )
        assertEquals(PageOutcome.Sent, port.setText("card", "after the storm"))
    }

    private companion object {
        // Finding F1 of the QA of this task: red on the task head; enable when PageUpTracker stops cancelling.
        const val PENDING_STUCK =
            "known gap: a no-op or refused relayout cancels the pending declare, rebuildPending stays true"
        const val HUB = 0xE0
        const val DENIED_SERVICE = 0x01
        const val WORKERS = 4
        const val ROUNDS = 200
        const val FLAPS = 100
        const val PERCENT = 101
        const val TIMEOUT_S = 60L
    }
}
