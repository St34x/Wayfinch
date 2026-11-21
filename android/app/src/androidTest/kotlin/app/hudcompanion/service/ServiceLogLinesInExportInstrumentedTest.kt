// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.ActivityManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.LogEvent
import app.hudcompanion.debug.LogRing
import app.hudcompanion.debug.RING_FILE
import app.hudcompanion.debug.collectBundle
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.377b R4-5 on a device: the service starts, the server link comes up and drops, the service stops, and each is one
 * ring line (`SERVICE_START`, `LINK_UP`, `LINK_DOWN`, `SERVICE_STOP`, each with a number) that "Export logs" (the
 * bundle it writes) shows, with no host, token or device id. The session is a stand-in that reports the changes the
 * test asks for (a debuggable build has no enrolled link).
 */
class ServiceLogLinesInExportInstrumentedTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val ring = File(target.filesDir, RING_FILE)
    private val session = ReportingSession()

    @Before
    fun setUp() {
        // an earlier test's service writes its `SERVICE_STOP` late (onDestroy queues it on the process-wide session
        // worker): wait until that service is gone and the ring stopped changing, then clear it
        drained()
        ring.delete()
        LinkWish(target).wanted = false
        LinkSessions.testSession = session
    }

    @After
    fun tearDown() {
        runCatching { LinkService.stop(target) }
        drained()
        LinkSessions.testSession = null
        LinkWish(target).wanted = false
        ring.delete()
    }

    @Test
    fun startUpDownStop_eachWritesOneLine_andExportLogsShowsThem() = upDownStop()

    @Test
    fun aSessionThatCannotRun_endsTheServiceWithTheEndedCode() = endsAtOnce()

    /** A stop line of an earlier service that lands in the ring after setUp must not be taken for this service's. */
    @Test
    fun upDownStop_ignoresLateLinesOfAnEarlierService() {
        lateLinesOfAnEarlierService()
        upDownStop()
    }

    @Test
    fun theEndedCode_ignoresLateLinesOfAnEarlierService() {
        lateLinesOfAnEarlierService()
        endsAtOnce()
    }

    private fun upDownStop() {
        val before = startLines()
        assertTrue("start refused", LinkService.startLink(target))
        within("the session opened") { session.opens.get() > 0 }
        awaitRealStart(before)
        session.report(LinkChange(up = true, state = LinkState.NO_CONNECTION))
        within("LINK_UP in the ring") { own().any { it.kind == LogEvent.Kind.LINK_UP } }
        session.report(LinkChange(up = false, state = LinkState.ACCESS_DENIED))
        within("LINK_DOWN in the ring") { own().any { it.kind == LogEvent.Kind.LINK_DOWN } }
        assertTrue("Stop refused", LinkService.stop(target))
        within("SERVICE_STOP in the ring") { own().any { it.kind == LogEvent.Kind.SERVICE_STOP } }
        assertEquals(
            listOf(
                LogEvent.Kind.SERVICE_START to 0,
                LogEvent.Kind.LINK_UP to 0,
                LogEvent.Kind.LINK_DOWN to 1,
                LogEvent.Kind.SERVICE_STOP to 2,
            ),
            own().map { it.kind to it.code },
        )
        val exported = collectBundle(target).lines().filter { it.startsWith("event.") }.map { it.substringAfter('=') }
        val last = exported.indexOfLast { it.endsWith(" ${LogEvent.Kind.SERVICE_START.name} 0") }
        val fromStart = exported.drop(last.coerceAtLeast(0))
        assertEquals(
            "the export shows the four lines: $exported",
            listOf("SERVICE_START 0", "LINK_UP 0", "LINK_DOWN 1", "SERVICE_STOP 2"),
            fromStart.map { it.substringAfter(' ') },
        )
    }

    private fun endsAtOnce() {
        session.endsAtOnce = true
        val before = startLines()
        LinkService.startLink(target)
        awaitRealStart(before)
        within("SERVICE_STOP in the ring") { own().any { it.kind == LogEvent.Kind.SERVICE_STOP } }
        val stop = own().last { it.kind == LogEvent.Kind.SERVICE_STOP }
        assertEquals(4, stop.code)
    }

    private fun startLines(): Int = LogRing(ring).events().count { it.kind == LogEvent.Kind.SERVICE_START }

    /**
     * Waits for the `SERVICE_START` this test's service writes, a new one after [before] were in the ring. A planted
     * earlier pair is the newest start until then, so [own] holds its stop and a wait for a stop would end on it.
     */
    private fun awaitRealStart(before: Int) = within("the real SERVICE_START in the ring") { startLines() > before }

    /** What an earlier test's service leaves behind when its worker writes after setUp cleared the ring. */
    private fun lateLinesOfAnEarlierService() {
        val old = LogRing(ring)
        val at = System.currentTimeMillis()
        old.append(LogEvent(at, LogEvent.Kind.SERVICE_START, 0))
        old.append(LogEvent(at, LogEvent.Kind.SERVICE_STOP, 2))
    }

    /**
     * The lines of the service this test started: from its own `SERVICE_START` on. Its instance is created after the
     * earlier one was destroyed, and both write through the one FIFO session worker, so every late line of an earlier
     * service is in front of this start line.
     */
    private fun own(): List<LogEvent> {
        val all = LogRing(ring).events()
        val from = all.indexOfLast { it.kind == LogEvent.Kind.SERVICE_START }
        return if (from < 0) emptyList() else all.drop(from)
    }

    /** Waits (best effort) until no service runs and the ring file has not changed for [QUIET_MS]. */
    private fun drained() {
        runCatching { within("the service gone") { !running() } }
        var seen = ringState()
        var since = SystemClock.uptimeMillis()
        val end = since + WAIT_MS
        while (SystemClock.uptimeMillis() - since < QUIET_MS && SystemClock.uptimeMillis() < end) {
            Thread.sleep(POLL_MS)
            val now = ringState()
            if (now != seen) {
                seen = now
                since = SystemClock.uptimeMillis()
            }
        }
    }

    private fun ringState(): Pair<Long, Long> = ring.length() to ring.lastModified()

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun running(): Boolean =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .any { it.service.className == LinkService::class.java.name }

    private fun within(
        what: String,
        holds: () -> Boolean,
    ) {
        val end = SystemClock.uptimeMillis() + WAIT_MS
        while (!holds()) {
            check(SystemClock.uptimeMillis() < end) { "never: $what" }
            Thread.sleep(POLL_MS)
        }
    }

    /** Remembers the service's callback; [report] stands for the link coming up or dropping. */
    private class ReportingSession : LinkSession {
        val opens = AtomicInteger()

        @Volatile var endsAtOnce = false

        @Volatile private var changed: (LinkChange) -> Unit = {}

        override fun watchLink(changed: (LinkChange) -> Unit) {
            this.changed = changed
        }

        override fun open(ended: () -> Unit) {
            opens.incrementAndGet()
            if (endsAtOnce) ended()
        }

        override fun close() = Unit

        fun report(change: LinkChange) = changed(change)
    }

    private companion object {
        const val WAIT_MS = 20_000L
        const val POLL_MS = 100L
        const val QUIET_MS = 600L
        const val MAX_SERVICES = 50
    }
}
