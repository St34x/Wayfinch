// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.HostRefusedException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * QA delta tests for the T1.155c fix round (module code part): modules that re-enter the registry, block or throw
 * while the revocation arrives. Generous bounds (5-15 s); a wrong implementation fails by a count or a flag.
 */
class RegistryDeltaModuleCodeTest {
    @Test
    fun `a start that revokes while another module runs gives one cut, one stop each, nothing starts after`() {
        val rig = DeltaRig()
        val early = rig.add(plain("early"))
        val trigger =
            rig.add(plain("trigger"), onStart = { rig.registry.stopAllRevoked() })
        val late = rig.add(plain("late"))
        listOf("early", "trigger", "late").forEach { rig.registry.enable(it) }
        rig.registry.onConnected()
        assertEquals(1, rig.http.calls.get())
        assertEquals(listOf(1, 1, 0), listOf(early.stops, trigger.stops, late.stops))
        assertEquals(0, late.starts, "a module after the revoking one was started")
        rig.registry.onConnected()
        assertEquals(listOf(1, 1, 0), listOf(early.starts, trigger.starts, late.starts))
        assertEquals(listOf(ModuleState.STOPPED), rig.states())
    }

    @Test
    @Disabled("known gap Q1: start() revokes (stop runs), then throws, and halt() stops it a second time")
    fun `a start that revokes and then throws still stops its module once`() {
        val rig = DeltaRig()
        val module =
            rig.add(plain("bad"), onStart = {
                rig.registry.stopAllRevoked()
                error("start failed after the revocation")
            })
        rig.registry.enable("bad")
        rig.registry.onConnected()
        assertTrue(rig.registry.revoked)
        assertEquals(1, module.stops, "stop() ran ${module.stops}x for one start")
    }

    @Test
    fun `a start that hands the revocation to another thread and waits for the cut is not deadlocked`() {
        val rig = DeltaRig()
        val seenCut = AtomicBoolean(false)
        val helper = AtomicReference<Thread>()
        rig.add(plain("waiter"), onStart = {
            helper.set(thread { rig.registry.stopAllRevoked() })
            // The cut runs outside the registry lock, so it must complete while this start() still holds it.
            val end = System.nanoTime() + 10_000_000_000L
            while (!rig.http.refusing && System.nanoTime() < end) Thread.sleep(10)
            seenCut.set(rig.http.refusing)
        })
        rig.registry.enable("waiter")
        rig.registry.onConnected()
        helper.get().join(10_000)
        assertTrue(seenCut.get(), "the cut waited for the registry lock held by start()")
        assertEquals(ModuleState.STOPPED, rig.registry.status("waiter")?.state)
    }

    @Test
    fun `a consent port that revokes inside verify leaves the module off and unstarted`() {
        val rig = DeltaRig()
        val module = rig.add(withHosts("todo", "api.example.com"))
        rig.registry.onConnected()
        val ask = rig.registry.enable("todo")
        assertInstanceOf(Change.NeedsConsent::class.java, ask)
        rig.consent.onVerify = { rig.registry.stopAllRevoked() }
        val result = rig.registry.grantConsent("todo", FakeToken((ask as Change.NeedsConsent).request))
        assertInstanceOf(Change.Refused::class.java, result)
        assertEquals(0, module.starts)
        assertEquals(1, rig.http.calls.get())
        assertTrue(rig.registry.status("todo")?.state != ModuleState.RUNNING)
    }

    @Test
    fun `a blocked start sees egress cut while it still runs, its late request is refused, then it stops once`() {
        val rig = DeltaRig()
        val inStart = CountDownLatch(1)
        val release = CountDownLatch(1)
        val firstSent = AtomicBoolean(false)
        val lateRefused = AtomicBoolean(false)
        val lateSent = AtomicBoolean(false)
        val module =
            rig.add(withHosts("todo", "api.example.com"), onStart = { ctx ->
                firstSent.set(runCatching { ctx.http.get("api.example.com", "/a") }.isSuccess)
                inStart.countDown()
                release.await(15, TimeUnit.SECONDS)
                val late = runCatching { ctx.http.get("api.example.com", "/b") }
                lateRefused.set(late.exceptionOrNull() is HostRefusedException)
                lateSent.set(late.isSuccess)
            })
        rig.registry.onConnected()
        val starting = thread { rig.enableWithConsent("todo") }
        assertTrue(inStart.await(5, TimeUnit.SECONDS))
        val begun = System.nanoTime()
        val revoking = thread { rig.registry.stopAllRevoked() }
        val cut = awaitTrue(10_000) { rig.http.refusing }
        val elapsedMs = (System.nanoTime() - begun) / 1_000_000
        val flagRead = AtomicBoolean(false)
        thread { flagRead.set(rig.registry.revoked) }.join(5_000)
        val stopsWhileBlocked = module.stops
        release.countDown()
        starting.join(10_000)
        revoking.join(10_000)
        assertTrue(cut, "egress was not cut within 10 s while a start() was blocked (waited $elapsedMs ms)")
        assertTrue(flagRead.get(), "revoked was false or unreadable while a start() was blocked")
        assertTrue(firstSent.get())
        assertEquals(0, stopsWhileBlocked, "stop() ran inside a start() that had not returned")
        assertTrue(lateRefused.get() && !lateSent.get(), "a request left the phone after the cut")
        assertEquals(1, module.stops)
        assertEquals(1, rig.http.sent.get())
        assertEquals(ModuleState.STOPPED, rig.state("todo"))
        assertEquals(Change.Refused(Refusal.REVOKED), rig.registry.enable("todo"))
    }

    @Test
    fun `a stop blocked in a session end does not delay the cut either`() {
        val rig = DeltaRig()
        val inStop = CountDownLatch(1)
        val release = CountDownLatch(1)
        val module =
            rig.add(plain("clock"), onStop = {
                inStop.countDown()
                release.await(15, TimeUnit.SECONDS)
            })
        rig.runAll("clock")
        val ending = thread { rig.registry.onDisconnected() }
        assertTrue(inStop.await(5, TimeUnit.SECONDS))
        val revoking = thread { rig.registry.stopAllRevoked() }
        val cut = awaitTrue(10_000) { rig.http.refusing }
        release.countDown()
        ending.join(10_000)
        revoking.join(10_000)
        assertTrue(cut, "egress was not cut within 10 s while a stop() was blocked in onDisconnected")
        assertEquals(1, module.stops, "the session-end stop and the revocation stop must not add up")
    }

    // -- a stop() that throws ------------------------------------------------------------------------------------

    @Test
    fun `a stop that throws an exception or an error in the revocation stop does not hide the others or repeat`() {
        val rig = DeltaRig()
        val boom = rig.add(plain("boom"), onStop = { error("boom") })
        val oops = rig.add(plain("oops"), onStop = { throw AssertionError("oops") })
        val fine = rig.add(plain("fine"))
        rig.runAll("boom", "oops", "fine")
        rig.registry.stopAllRevoked()
        rig.registry.stopAllRevoked()
        assertEquals(listOf(1, 1, 1), listOf(boom.stops, oops.stops, fine.stops))
        assertEquals(1, rig.http.calls.get())
        assertEquals(listOf(ModuleState.STOPPED), rig.states())
    }

    @Test
    fun `a stop that throws inside disable still ends disabled without a grant, no second stop on revoke`() {
        val rig = DeltaRig()
        val module = rig.add(withHosts("todo", "api.example.com"), onStop = { error("stop failed") })
        rig.registry.onConnected()
        rig.enableWithConsent("todo")
        assertEquals(ModuleState.RUNNING, rig.state("todo"))
        assertEquals(Change.Applied(ModuleState.DISABLED), rig.registry.disable("todo"))
        assertEquals(Grant.NONE, rig.registry.status("todo")?.granted)
        rig.registry.stopAllRevoked()
        assertEquals(1, module.stops)
        assertEquals(ModuleState.DISABLED, rig.state("todo"))
    }

    private fun awaitTrue(
        millis: Long,
        condition: () -> Boolean,
    ): Boolean {
        val end = System.nanoTime() + millis * 1_000_000
        while (System.nanoTime() < end) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }
}
