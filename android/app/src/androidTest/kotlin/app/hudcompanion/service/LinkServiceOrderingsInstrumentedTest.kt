// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The orderings of Start and Stop against the always-on service that the race rows do not cover: Stop first, a double
 * Stop, Stop at once after the first Start, many cycles in both directions, and a wish that outlived its process. Every
 * row judges only the final state, after the commands have drained; the wish is written by the caller when it asks.
 */
class LinkServiceOrderingsInstrumentedTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val session = Counting()

    @Before
    fun setUp() {
        LinkWish(target).wanted = false
        LinkSessions.testSession = session
    }

    @After
    fun tearDown() {
        runCatching { LinkService.stop(target) }
        runCatching { within("the service gone") { services().isEmpty() } }
        LinkSessions.testSession = null
        LinkWish(target).wanted = false
    }

    @Test
    fun aStopBeforeAnyStart_leavesNoServiceAndNoLinkAndALaterStartOpensIt() {
        LinkService.stop(target)
        Thread.sleep(DRAIN_MS)
        assertTrue("a Stop alone left a service", services().isEmpty())
        assertEquals("a Stop alone opened the link", 0, session.opens.get())
        assertFalse(LinkWish(target).wanted)
        LinkService.startLink(target)
        within("the link open") { open() == 1 }
        assertTrue("the wish was lost", LinkWish(target).wanted)
        assertEquals(1, services().size)
    }

    @Test
    fun aStopFirstThenAStart_endsWithTheLinkOpen() {
        repeat(PAIRS) {
            LinkService.stop(target)
            LinkService.startLink(target)
        }
        within("the link open") { open() == 1 && services().size == 1 }
        Thread.sleep(DRAIN_MS)
        assertEquals("opens=${session.opens.get()} closes=${session.closes.get()}", 1, open())
        assertTrue("the wish was lost", LinkWish(target).wanted)
    }

    @Test
    fun aDoubleStop_closesTheLinkOnceAndLeavesNoService() {
        LinkService.startLink(target)
        within("the link open") { open() == 1 }
        LinkService.stop(target)
        LinkService.stop(target)
        within("the service gone") { services().isEmpty() }
        Thread.sleep(DRAIN_MS)
        assertEquals("closed more or less than once", 1, session.closes.get())
        assertEquals(1, session.opens.get())
        assertFalse(LinkWish(target).wanted)
    }

    @Test
    fun aStopAtOnceAfterTheFirstStart_leavesNoLinkOpenAndNoService() {
        LinkService.startLink(target)
        LinkService.stop(target)
        within("the service gone") { services().isEmpty() }
        Thread.sleep(DRAIN_MS)
        assertEquals("a link stayed open", 0, open())
        assertFalse(LinkWish(target).wanted)
    }

    @Test
    fun aStartAfterAStopDuringTheFirstStart_endsWithTheLinkOpen() {
        LinkService.startLink(target)
        LinkService.stop(target)
        LinkService.startLink(target)
        within("the link open") { open() == 1 && services().size == 1 }
        Thread.sleep(DRAIN_MS)
        assertEquals(1, open())
        assertTrue(LinkWish(target).wanted)
    }

    @Test
    fun manyCyclesEndingOnStart_endWithOneLinkOpenAndOneService() {
        repeat(CYCLES) {
            LinkService.startLink(target)
            LinkService.stop(target)
        }
        LinkService.startLink(target)
        within("the link open") { open() == 1 && services().size == 1 }
        Thread.sleep(DRAIN_MS)
        val state = "services=${services().size} opens=${session.opens.get()} closes=${session.closes.get()}"
        assertEquals(state, 1, open())
        assertEquals(state, 1, services().size)
        assertTrue("the wish was lost: $state", LinkWish(target).wanted)
    }

    @Test
    fun manyCyclesEndingOnStop_endWithNoLinkNoServiceAndNoWish() {
        repeat(CYCLES) {
            LinkService.startLink(target)
            LinkService.stop(target)
        }
        within("the service gone") { services().isEmpty() }
        Thread.sleep(DRAIN_MS)
        val state = "services=${services().size} opens=${session.opens.get()} closes=${session.closes.get()}"
        assertEquals(state, 0, open())
        assertFalse("the wish is set: $state", LinkWish(target).wanted)
    }

    @Test
    fun aWishLeftByADeadProcess_isOpenedByTheSystemsRestartAndNotWhenItIsGone() {
        // the process died after the caller wrote the wish and before the worker ran: a restart carries no intent
        LinkWish(target).wanted = true
        target.startForegroundService(Intent(target, LinkService::class.java))
        within("the restart opened the wanted link") { open() == 1 }
        LinkService.stop(target)
        within("the service gone") { services().isEmpty() }
        // the process died after a Stop was asked and before the worker closed: no wish, nothing may open
        val opens = session.opens.get()
        LinkWish(target).wanted = false
        target.startForegroundService(Intent(target, LinkService::class.java))
        within("the restart with no wish stopped the service") { services().isEmpty() }
        Thread.sleep(DRAIN_MS)
        assertEquals("a restart with no wish opened the link", opens, session.opens.get())
        assertEquals(0, open())
    }

    private fun open() = session.opens.get() - session.closes.get()

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun services(): List<ActivityManager.RunningServiceInfo> =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .filter { it.service.className == LinkService::class.java.name }

    private fun within(
        what: String,
        holds: () -> Boolean,
    ) {
        val end = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_S)
        while (!holds()) {
            check(SystemClock.uptimeMillis() < end) { "never: $what" }
            Thread.sleep(POLL_MS)
        }
    }

    private class Counting : LinkSession {
        val opens = AtomicInteger()
        val closes = AtomicInteger()

        override fun open(ended: () -> Unit) {
            opens.incrementAndGet()
        }

        override fun close() {
            closes.incrementAndGet()
        }
    }

    private companion object {
        const val PAIRS = 10
        const val CYCLES = 100
        const val DRAIN_MS = 2_000L
        const val WAIT_S = 20L
        const val POLL_MS = 100L
        const val MAX_SERVICES = 50
    }
}
