// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.link.revoke.FakePrefs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.cancellation.CancellationException

private const val WAIT_S = 10L
private const val WAIT_MS = 10_000L
private const val SETTLE_MS = 300L

/** T1.23n r1 REV S1-S3, QA F1: the gate itself, without stores. */
class EnrolStartupGateTest {
    @Test
    fun theMarkerOfTheAppUsesTheProcessGate() {
        assertSame(EnrolStartupGate.PROCESS, EnrolMarker(FakePrefs().prefs).gate)
    }

    @Test
    fun aFirstCheckThatThrowsIsRunAgainByTheNextCall() {
        val gate = EnrolStartupGate()
        var calls = 0
        assertThrows(CancellationException::class.java) {
            gate.once {
                calls++
                throw CancellationException("cancelled")
            }
        }
        assertEquals(EnrolResult.Failed, gate.once { failedAfter { calls++ } })
        assertNull(gate.once { failedAfter { calls++ } }, "after a check that returned")
        assertEquals(2, calls, "check calls")
    }

    private fun failedAfter(count: () -> Unit): EnrolResult {
        count()
        return EnrolResult.Failed
    }

    @Test
    fun aRunWhoseCheckThrowsRunsNoBodyAndTheNextRunChecksAgain() {
        val gate = EnrolStartupGate()
        var checks = 0
        var bodies = 0
        assertThrows(IllegalArgumentException::class.java) {
            gate.guarded({
                checks++
                throw IllegalArgumentException("check")
            }) { bodies++ }
        }
        assertEquals(0, bodies, "bodies after a throwing check")
        gate.guarded({ checks++ }) { bodies++ }
        gate.guarded({ checks++ }) { bodies++ }
        assertEquals(2, checks, "checks")
        assertEquals(2, bodies, "bodies")
        assertNull(gate.once { EnrolResult.Failed })
    }

    @Test
    fun aCheckAfterTheFirstReturnsAtOnceWhileARunHoldsTheLock() {
        val gate = EnrolStartupGate()
        val inBody = CountDownLatch(1)
        val release = CountDownLatch(1)
        val runner =
            thread {
                gate.guarded({}) {
                    inBody.countDown()
                    release.await(WAIT_S, TimeUnit.SECONDS)
                }
            }
        assertTrue(inBody.await(WAIT_S, TimeUnit.SECONDS), "the run is in its body")
        var result: EnrolResult? = EnrolResult.Failed
        var called = false
        val checker =
            thread {
                result =
                    gate.once {
                        called = true
                        EnrolResult.Failed
                    }
            }
        checker.join(SETTLE_MS)
        val waited = checker.isAlive
        release.countDown()
        runner.join(WAIT_MS)
        checker.join(WAIT_MS)
        assertFalse(waited, "the check waited for the run")
        assertNull(result)
        assertFalse(called, "the check body ran")
    }
}
