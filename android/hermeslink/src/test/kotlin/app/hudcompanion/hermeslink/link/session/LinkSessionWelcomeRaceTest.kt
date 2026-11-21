// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Review T1.24b-r2 should-fix 1: the `welcome` and the `welcome` deadline have exactly one winner (one `settled` flag
 * that both compare-and-set). The deadline's future cannot decide it: while the deadline task runs, and before its own
 * `terminal` cancels the future, `cancel(false)` still answers true. The first test holds the deadline exactly there.
 */
class LinkSessionWelcomeRaceTest {
    @Test
    fun `a welcome while the deadline task already runs wins, and that deadline does not end the connection`() {
        val rig = SessionRig(welcomeMillis = RACE_DEADLINE_MILLIS)
        val running = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        rig.timed = { task ->
            Runnable {
                running.countDown()
                release.await(RACE_WAIT, MS)
                task.run()
                finished.countDown()
            }
        }
        assertTrue(rig.open())
        rig.upgrade()
        assertTrue(running.await(RACE_WAIT, MS), "the deadline task did not start")
        rig.text(Frames.welcome(1))
        release.countDown()
        assertTrue(finished.await(RACE_WAIT, MS), "the deadline task did not finish")
        assertEquals(1, rig.welcomes.size)
        assertEquals(emptyList<Any>(), rig.decisions.toList(), "the deadline also ended the welcomed connection")
        assertFalse(rig.socket.cancelled)
        assertFalse(rig.log.any { "welcome_timeout" in it }, rig.log.toString())
    }

    @Test
    fun `a welcome decoded while the deadline ends the connection is not taken after its Lost`() {
        val rig = SessionRig(welcomeMillis = RACE_DEADLINE_MILLIS)
        val welcome = Frames.welcome(1)
        val inDecode = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reader = Thread({ rig.text(welcome) }, "race-reader")
        rig.beforeDecode = {
            if (it == welcome) {
                inDecode.countDown()
                release.await(RACE_WAIT, MS)
            }
        }
        rig.whenDecided = {
            release.countDown()
            reader.join(RACE_WAIT)
        }
        assertTrue(rig.open())
        // The session's one timer thread is held until the reader sits in the welcome decode, so the deadline can
        // only run while that decode is in progress, and the decode only ends inside the deadline's `decided`.
        rig.session.schedule(Duration.ZERO) { inDecode.await(RACE_WAIT, MS) }
        rig.upgrade()
        reader.start()
        reader.join(RACE_WAIT * 2)
        assertFalse(reader.isAlive, "the reader did not finish")
        assertEquals(0L, inDecode.count, "the reader never reached the welcome decode")
        assertEquals(1, rig.decisions.size, rig.decisions.toString())
        assertEquals(LinkState.NO_CONNECTION, rig.decisions.single().state)
        assertEquals(emptyList<Any>(), rig.welcomes.toList(), "welcomed after the connection's Lost")
        assertFalse(rig.log.any { it == "link: welcome" }, rig.log.toString())
        assertTrue("link: ended welcome_timeout" in rig.log, rig.log.toString())
    }

    @Test
    fun `N1 a welcome decoded while onFailure ends the connection on another thread is never taken`() {
        val rig = SessionRig()
        val welcome = Frames.welcome(1)
        val inDecode = CountDownLatch(1)
        val release = CountDownLatch(1)
        rig.beforeDecode = {
            if (it == welcome) {
                inDecode.countDown()
                release.await(RACE_WAIT, MS)
            }
        }
        assertTrue(rig.open())
        rig.upgrade()
        val reader = Thread({ rig.text(welcome) }, "race-reader").apply { start() }
        assertTrue(inDecode.await(RACE_WAIT, MS), "the reader never reached the welcome decode")
        val writer = Thread({ rig.failed() }, "race-writer").apply { start() }
        writer.join(RACE_WAIT)
        assertEquals(listOf<LinkEvent>(LinkEvent.Lost), rig.endings.toList(), "one decided with Lost first")
        release.countDown()
        reader.join(RACE_WAIT)
        assertFalse(reader.isAlive, "the reader did not finish")
        assertEquals(1, rig.decisions.size, rig.decisions.toString())
        assertEquals(emptyList<Any>(), rig.welcomes.toList(), "welcomed after the connection's decided")
        assertFalse(rig.log.any { it == "link: welcome" }, rig.log.toString())
    }
}

private const val RACE_DEADLINE_MILLIS = 50L
private const val RACE_WAIT = 5_000L
private val MS = TimeUnit.MILLISECONDS
