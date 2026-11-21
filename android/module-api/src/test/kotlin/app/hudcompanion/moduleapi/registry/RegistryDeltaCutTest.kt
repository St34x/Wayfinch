// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * QA delta tests for the T1.155c fix round (cut part), written against the contract (cut once, cut first, retried
 * after a failure, `revoked` readable) and not against the developer's tests. Every wait has a generous bound
 * (5-10 s), so a slow machine does not make a green run flaky; a wrong implementation fails by a count or a flag.
 */
class RegistryDeltaCutTest {
    @Test
    fun `two threads revoke while the cut is held open, one cut, the second caller waits, each stop once`() {
        val rig = DeltaRig()
        val a = rig.add(plain("alpha"))
        val b = rig.add(plain("beta"))
        rig.runAll("alpha", "beta")
        val inCut = CountDownLatch(1)
        val release = CountDownLatch(1)
        rig.http.onCut = {
            inCut.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        val first = thread { rig.registry.stopAllRevoked() }
        assertTrue(inCut.await(5, TimeUnit.SECONDS))
        val secondReturned = AtomicBoolean(false)
        val cutWhenSecondReturned = AtomicBoolean(false)
        val second =
            thread {
                rig.registry.stopAllRevoked()
                cutWhenSecondReturned.set(rig.http.refusing)
                secondReturned.set(true)
            }
        Thread.sleep(300)
        assertEquals(1, rig.http.calls.get(), "the second caller entered refuseAll while the first was inside it")
        assertFalse(secondReturned.get(), "the second caller returned before the cut was done")
        release.countDown()
        first.join(10_000)
        second.join(10_000)
        assertEquals(1, rig.http.calls.get())
        assertEquals(1, rig.http.maxInside.get())
        assertTrue(cutWhenSecondReturned.get(), "the second caller returned while egress was still open")
        assertEquals(listOf(1, 1), listOf(a.stops, b.stops))
    }

    @Test
    fun `the first of two concurrent revokers sees its cut fail, the waiting one retries it, exactly one throws`() {
        val rig = DeltaRig()
        val a = rig.add(plain("alpha"))
        rig.runAll("alpha")
        rig.http.failures.set(1)
        val inCut = CountDownLatch(1)
        val release = CountDownLatch(1)
        rig.http.onCut = { n ->
            if (n == 1) {
                inCut.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val errors = ConcurrentLinkedQueue<Throwable>()
        val first = thread { runCatching { rig.registry.stopAllRevoked() }.onFailure { errors += it } }
        assertTrue(inCut.await(5, TimeUnit.SECONDS))
        val second = thread { runCatching { rig.registry.stopAllRevoked() }.onFailure { errors += it } }
        Thread.sleep(300)
        release.countDown()
        first.join(10_000)
        second.join(10_000)
        assertEquals(1, errors.size, "exactly the caller whose refuseAll failed must see the failure: $errors")
        assertEquals(2, rig.http.calls.get())
        assertTrue(rig.http.refusing, "the waiting caller did not retry the failed cut")
        assertEquals(1, a.stops)
    }

    @Test
    fun `refuseAll that throws on the first and the second call is retried until it works, modules stop once`() {
        val rig = DeltaRig()
        val a = rig.add(plain("alpha"))
        val b = rig.add(plain("beta"))
        rig.runAll("alpha", "beta")
        rig.http.failures.set(2)
        val one = assertThrows(IllegalStateException::class.java) { rig.registry.stopAllRevoked() }
        assertEquals("refuseAll failed #1", one.message)
        assertTrue(rig.registry.revoked)
        assertFalse(rig.http.refusing)
        assertEquals(listOf(1, 1), listOf(a.stops, b.stops), "the modules are stopped even when the cut failed")
        val two = assertThrows(IllegalStateException::class.java) { rig.registry.stopAllRevoked() }
        assertEquals("refuseAll failed #2", two.message)
        assertFalse(rig.http.refusing)
        assertEquals(listOf(1, 1), listOf(a.stops, b.stops), "a retry of the cut must not stop the modules again")
        rig.registry.stopAllRevoked()
        assertTrue(rig.http.refusing)
        assertEquals(3, rig.http.calls.get())
        rig.registry.stopAllRevoked()
        assertEquals(3, rig.http.calls.get(), "refuseAll was called again after it had worked")
        assertEquals(listOf(1, 1), listOf(a.stops, b.stops))
    }

    @Test
    fun `a failing stop and a failing refuseAll at once report the cut failure and stop the others`() {
        val rig = DeltaRig()
        val bad = rig.add(plain("bad"), onStop = { error("stop failed") })
        val good = rig.add(plain("good"))
        rig.runAll("bad", "good")
        rig.http.failures.set(1)
        val error = assertThrows(IllegalStateException::class.java) { rig.registry.stopAllRevoked() }
        assertEquals("refuseAll failed #1", error.message, "the stop failure hid the cut failure")
        assertEquals(listOf(1, 1), listOf(bad.stops, good.stops))
    }

    @Test
    fun `revoked becomes true for a thread that only spins on it`() {
        val rig = DeltaRig()
        val seen = AtomicBoolean(false)
        val spinning = CountDownLatch(1)
        val reader =
            thread {
                spinning.countDown()
                while (!rig.registry.revoked) Thread.onSpinWait()
                seen.set(true)
            }
        assertTrue(spinning.await(5, TimeUnit.SECONDS))
        assertFalse(rig.registry.revoked)
        rig.registry.stopAllRevoked()
        reader.join(10_000)
        assertTrue(seen.get(), "a spinning reader never saw revoked")
    }

    @Test
    fun `while the core's refuseAll hangs, revoked is true and the registry still answers`() {
        val rig = DeltaRig()
        rig.add(plain("alpha"))
        rig.add(plain("beta"))
        rig.runAll("alpha")
        val inCut = CountDownLatch(1)
        val release = CountDownLatch(1)
        rig.http.onCut = {
            inCut.countDown()
            release.await(15, TimeUnit.SECONDS)
        }
        val revoking = thread { rig.registry.stopAllRevoked() }
        assertTrue(inCut.await(5, TimeUnit.SECONDS))
        val answers = AtomicReference<List<Any?>>()
        val asking =
            thread {
                answers.set(listOf(rig.registry.revoked, rig.registry.enable("beta"), rig.registry.statuses.size))
            }
        asking.join(5_000)
        release.countDown()
        revoking.join(10_000)
        val got = answers.get()
        assertNotNull(got, "the registry did not answer within 5 s while refuseAll hung")
        assertEquals(listOf<Any?>(true, Change.Refused(Refusal.REVOKED), 2), got)
        assertEquals(ModuleState.STOPPED, rig.state("alpha"))
    }
}
