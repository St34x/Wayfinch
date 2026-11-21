// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private const val EDGE_WAIT_S = 10L
private const val EDGE_WAIT_MS = 10_000L
private const val EDGE_SETTLE_MS = 300L
private const val CALLERS = 8

/** The paths of [EnrolStartupGate] the first gate test leaves out: what counts as a returned check, who waits. */
class EnrolStartupGateEdgeTest {
    @Test
    fun aFirstCheckThatFindsNothingStillUsesUpTheCheck() {
        val gate = EnrolStartupGate()
        assertNull(gate.once { null })
        var calls = 0
        assertNull(
            gate.once {
                calls++
                EnrolResult.Failed
            },
        )
        assertEquals(0, calls, "bodies after a check that returned null")
    }

    @Test
    fun aRunAfterAReturnedCheckRunsItsBodyAndNoCheck() {
        val gate = EnrolStartupGate()
        assertEquals(EnrolResult.Failed, gate.once { EnrolResult.Failed })
        var checks = 0
        val body = gate.guarded({ checks++ }) { "ran" }
        assertEquals("ran", body)
        assertEquals(0, checks, "checks of a run after the process check")
    }

    @Test
    fun aRunThatChecksFirstLeavesNothingForALaterStartupCheck() {
        val gate = EnrolStartupGate()
        gate.guarded({}) { }
        var calls = 0
        assertNull(
            gate.once {
                calls++
                EnrolResult.Failed
            },
        )
        assertEquals(0, calls, "startup check bodies after a run")
    }

    @Test
    fun aBodyThatThrowsReleasesTheLockAndKeepsTheCheckDone() {
        val gate = EnrolStartupGate()
        var checks = 0
        assertThrows(IllegalStateException::class.java) {
            gate.guarded({ checks++ }) { error("body") }
        }
        assertEquals("next", gate.guarded({ checks++ }) { "next" })
        assertEquals(1, checks, "checks")
        assertNull(gate.once { EnrolResult.Failed })
    }

    @Test
    fun aFirstCheckThatThrowsAnErrorIsRunAgainByTheNextCall() {
        val gate = EnrolStartupGate()
        assertThrows(AssertionError::class.java) { gate.once { throw AssertionError("kill") } }
        assertEquals(EnrolResult.Failed, gate.once { EnrolResult.Failed })
        assertNull(gate.once { EnrolResult.Failed })
    }

    @Test
    fun aRunWhoseCheckThrewLeavesTheFirstCheckToTheNextStartupCall() {
        val gate = EnrolStartupGate()
        assertThrows(IllegalArgumentException::class.java) {
            gate.guarded({ throw IllegalArgumentException("check") }) { }
        }
        assertEquals(EnrolResult.Failed, gate.once { EnrolResult.Failed })
    }

    @Test
    fun manyCallersAtOnceRunTheFirstCheckOnceAndExactlyOneGetsItsResult() {
        val gate = EnrolStartupGate()
        val checks = AtomicInteger()
        val results = arrayOfNulls<EnrolResult>(CALLERS)
        val start = CountDownLatch(1)
        val callers =
            List(CALLERS) { i ->
                thread {
                    start.await(EDGE_WAIT_S, TimeUnit.SECONDS)
                    results[i] =
                        gate.once {
                            checks.incrementAndGet()
                            Thread.sleep(EDGE_SETTLE_MS / 10)
                            EnrolResult.Failed
                        }
                }
            }
        start.countDown()
        callers.forEach { it.join(EDGE_WAIT_MS) }
        assertEquals(1, checks.get(), "check bodies")
        assertEquals(1, results.count { it != null }, "callers with a result")
    }

    @Test
    fun aCallerWaitingOnAFirstCheckThatThrowsRunsItsOwnCheckAfterwards() {
        val gate = EnrolStartupGate()
        val inCheck = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first =
            thread {
                runCatching {
                    gate.once {
                        inCheck.countDown()
                        release.await(EDGE_WAIT_S, TimeUnit.SECONDS)
                        error("first check")
                    }
                }
            }
        assertTrue(inCheck.await(EDGE_WAIT_S, TimeUnit.SECONDS), "the first check started")
        var second: EnrolResult? = null
        val waiting = thread { second = gate.once { EnrolResult.Failed } }
        waiting.join(EDGE_SETTLE_MS)
        release.countDown()
        first.join(EDGE_WAIT_MS)
        waiting.join(EDGE_WAIT_MS)
        assertEquals(EnrolResult.Failed, second)
    }
}
