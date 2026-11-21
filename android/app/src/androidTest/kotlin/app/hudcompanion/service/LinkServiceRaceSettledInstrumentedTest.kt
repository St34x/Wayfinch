// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.ActivityManager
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
 * Rapid start/Stop pairs against the always-on service, judged only after the intents have drained: the final state
 * follows the last command whatever the order the service saw the pairs in (the service handles intents in order, so a
 * check taken while an earlier Stop is still queued reads a transient state).
 */
class LinkServiceRaceSettledInstrumentedTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val session = Counting()

    @Before
    fun setUp() {
        LinkWish(target).wanted = false
        LinkSessions.testSession = session
    }

    @After
    fun tearDown() {
        runCatching { stop() }
        runCatching { within("the service gone") { services().isEmpty() } }
        LinkSessions.testSession = null
        LinkWish(target).wanted = false
    }

    @Test
    fun twentyFiveStartStopPairsThenAStart_endWithOneServiceTheLinkOpenAndTheWishSet() {
        repeat(PAIRS) {
            link()
            stop()
        }
        link()
        val wanted = { services().size == 1 && session.opens.get() - session.closes.get() == 1 }
        runCatching { within("the wanted state", wanted) }
        Thread.sleep(DRAIN_MS)
        val state = "services=${services().size} opens=${session.opens.get()} closes=${session.closes.get()}"
        assertEquals("not one service after the last start: $state", 1, services().size)
        assertEquals("the wanted link is not open: $state", 1, session.opens.get() - session.closes.get())
        assertTrue("the wish was lost: $state", LinkWish(target).wanted)
        assertTrue("not foreground: $state", services().single().foreground)
    }

    @Test
    fun twentyFiveStartStopPairs_endWithNoServiceNoOpenLinkAndNoWish() {
        repeat(PAIRS) {
            link()
            stop()
        }
        runCatching { within("the service gone") { services().isEmpty() } }
        Thread.sleep(DRAIN_MS)
        val state = "services=${services().size} opens=${session.opens.get()} closes=${session.closes.get()}"
        assertTrue("a service is left after the last Stop: $state", services().isEmpty())
        assertEquals("a link is left open after the last Stop: $state", 0, session.opens.get() - session.closes.get())
        assertFalse("the wish is set after the last Stop: $state", LinkWish(target).wanted)
    }

    private fun link() {
        LinkService.startLink(target)
    }

    private fun stop() {
        LinkService.stop(target)
    }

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
        const val PAIRS = 25
        const val DRAIN_MS = 2_000L
        const val WAIT_S = 20L
        const val POLL_MS = 100L
        const val MAX_SERVICES = 50
    }
}
