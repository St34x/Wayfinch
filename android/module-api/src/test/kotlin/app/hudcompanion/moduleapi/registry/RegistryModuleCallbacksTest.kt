// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.fake.FakeModuleHost
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Module code that calls back into the registry, throws or blocks while the registry holds its lock. */
class RegistryModuleCallbacksTest {
    @Test
    fun `a module whose manifest cannot be read leaves the registry unchanged and usable`() {
        val rig = QaRig()
        rig.add(plain("clock"))
        runCatching { rig.registry.register(UnreadableManifestModule()) }
        assertEquals(listOf("clock"), rig.registry.statuses.map { it.manifest.id })
        assertEquals(Change.Applied(ModuleState.DISABLED), rig.registry.register(ScriptedModule(plain("date"))))
    }

    @Test
    fun `a start that revokes everything is stopped once and nothing starts after`() {
        val rig = QaRig()
        val bad = rig.add(plain("clock"), onStart = { rig.registry.stopAllRevoked() })
        val other = rig.add(plain("date"))
        rig.registry.enable("clock")
        rig.registry.enable("date")
        rig.registry.onConnected()
        assertEquals(listOf(1, 1), listOf(bad.starts, bad.stops))
        assertEquals(1, rig.http.refuseAllCalls)
        assertEquals(0, other.starts)
        assertEquals(ModuleState.STOPPED, rig.state("clock"))
        rig.registry.onDisconnected()
        rig.registry.onConnected()
        assertEquals(listOf(1, 1, 0), listOf(bad.starts, bad.stops, other.starts))
    }

    @Test
    fun `a stop that calls the revocation stop again repeats neither the cut nor the other stops`() {
        val rig = QaRig()
        val a = rig.add(plain("clock"), onStop = { rig.registry.stopAllRevoked() })
        val b = rig.add(plain("date"))
        rig.registry.enable("clock")
        rig.registry.enable("date")
        rig.registry.onConnected()
        rig.registry.stopAllRevoked()
        assertEquals(listOf(1, 1), listOf(a.stops, b.stops))
        assertEquals(1, rig.http.refuseAllCalls)
    }

    @Test
    fun `a stop that tries to switch its own module on during the revocation stop is refused`() {
        val rig = QaRig()
        var answer: Change? = null
        val clock = rig.add(plain("clock"), onStop = { answer = rig.registry.enable("clock") })
        rig.registry.enable("clock")
        rig.registry.onConnected()
        rig.registry.stopAllRevoked()
        assertEquals(Change.Refused(Refusal.REVOKED), answer)
        assertEquals(ModuleState.STOPPED, rig.state("clock"))
        assertEquals(1, clock.starts)
    }

    @Test
    fun `a start that registers another module does not break the loop over the modules`() {
        val rig = QaRig()
        val late = ScriptedModule(plain("date"))
        val clock = rig.add(plain("clock"), onStart = { rig.registry.register(late) })
        val third = rig.add(plain("alarm"))
        rig.registry.enable("clock")
        rig.registry.enable("alarm")
        rig.registry.onConnected()
        assertEquals(listOf(1, 1), listOf(clock.starts, third.starts))
        assertEquals(ModuleState.DISABLED, rig.state("date"))
    }

    @Test
    fun `a start that switches a second module on starts it once, not twice`() {
        val rig = QaRig()
        rig.add(plain("clock"), onStart = { rig.registry.enable("date") })
        val second = rig.add(plain("date"))
        rig.registry.enable("clock")
        rig.registry.onConnected()
        assertEquals(1, second.starts)
        assertEquals(ModuleState.RUNNING, rig.state("date"))
    }

    @Test
    fun `a start that switches a later module off before the loop reaches it keeps it off`() {
        val rig = QaRig()
        rig.add(plain("clock"), onStart = { rig.registry.disable("date") })
        val victim = rig.add(plain("date"))
        rig.registry.enable("date")
        rig.registry.enable("clock")
        rig.registry.onConnected()
        assertEquals(0, victim.starts)
        assertEquals(ModuleState.DISABLED, rig.state("date"))
    }

    @Test
    fun `a context factory that throws leaves that module stopped and the others start`() {
        val registry =
            ModuleRegistry(LoggingHttp(EventLog()), FakeConsent()) { manifest, _ ->
                check(manifest.id != "clock") { "no context for clock" }
                FakeModuleHost(manifest).context
            }
        val modules = listOf("clock", "date").map { ScriptedModule(plain(it)) }
        modules.forEach { registry.register(it) }
        modules.forEach { registry.enable(it.manifest.id) }
        registry.onConnected()
        assertEquals(listOf(0, 1), modules.map { it.starts })
        assertEquals(ModuleState.STOPPED, registry.status("clock")?.state)
        assertEquals(ModuleState.RUNNING, registry.status("date")?.state)
    }

    @Test
    fun `a start that throws an Error is contained like an exception`() {
        val rig = QaRig()
        val bad = rig.add(plain("clock"), onStart = { throw StackOverflowError() })
        val good = rig.add(plain("date"))
        rig.registry.enable("clock")
        rig.registry.enable("date")
        rig.registry.onConnected()
        assertEquals(listOf(1, 1), listOf(bad.stops, good.starts))
        assertEquals(ModuleState.STOPPED, rig.state("clock"))
    }

    @Test
    @Disabled("known gap S3: start() writes STOPPED over the DISABLED a re-entrant disable set, the grant is gone")
    fun `a module that disables itself in start and then throws stays off and is not started again`() {
        val rig = QaRig()
        val rogue =
            rig.add(withHosts("weather", "api.example.com"), onStart = {
                rig.registry.disable("weather")
                error("boom")
            })
        rig.enableOnlineWithConsent(rogue)
        assertEquals(ModuleState.DISABLED, rig.state("weather"))
        assertEquals(Grant.NONE, rig.registry.status("weather")?.granted)
        rig.registry.onDisconnected()
        rig.registry.onConnected()
        assertEquals(1, rogue.starts)
    }

    @Test
    fun `a start that blocks does not delay the revocation stop`() {
        val rig = QaRig()
        val inStart = CountDownLatch(1)
        val release = CountDownLatch(1)
        rig.add(plain("clock"), onStart = {
            inStart.countDown()
            release.await(10, TimeUnit.SECONDS)
        })
        rig.registry.enable("clock")
        val connecting = thread { rig.registry.onConnected() }
        assertTrue(inStart.await(5, TimeUnit.SECONDS))
        val revoking = thread { rig.registry.stopAllRevoked() }
        val cutInTime = waitFor(2_000) { rig.http.refuseAllCalls == 1 }
        release.countDown()
        connecting.join(5_000)
        revoking.join(5_000)
        assertTrue(cutInTime, "egress was not cut within 2 s of the revocation while a start() was blocked")
    }

    @Test
    fun `a stop that blocks inside disable does not delay the egress cut of the revocation stop`() {
        val rig = QaRig()
        val inStop = CountDownLatch(1)
        val release = CountDownLatch(1)
        val clock =
            rig.add(plain("clock"), onStop = {
                inStop.countDown()
                release.await(10, TimeUnit.SECONDS)
            })
        rig.registry.enable("clock")
        rig.registry.onConnected()
        val disabling = thread { rig.registry.disable("clock") }
        assertTrue(inStop.await(5, TimeUnit.SECONDS))
        val revoking = thread { rig.registry.stopAllRevoked() }
        val cutInTime = waitFor(500) { rig.http.refuseAllCalls == 1 }
        val seen = AtomicBoolean(false)
        thread { seen.set(rig.registry.revoked) }.join(500)
        val seenInTime = seen.get()
        release.countDown()
        disabling.join(5_000)
        revoking.join(5_000)
        assertTrue(cutInTime, "egress was not cut within 500 ms of the revocation while a stop() was blocked")
        assertTrue(seenInTime, "revoked could not be read within 500 ms while a stop() was blocked")
        assertEquals(listOf(1, 1), listOf(clock.stops, rig.http.refuseAllCalls))
        assertEquals(ModuleState.DISABLED, rig.state("clock"))
    }

    @Test
    fun `a start that keeps sending gets no request out after the revocation stop was entered`() {
        val rig = QaRig()
        val sending = CountDownLatch(1)
        val release = CountDownLatch(1)
        val entered = AtomicBoolean(false)
        val sentAfter = AtomicInteger()
        val refusedAfter = AtomicInteger()
        rig.add(withHosts("todo", "api.example.com"), onStart = { ctx ->
            while (!release.await(20, TimeUnit.MILLISECONDS)) {
                val late = entered.get()
                val sent = runCatching { ctx.http.get("api.example.com", "/poll") }.isSuccess
                sending.countDown()
                if (late) (if (sent) sentAfter else refusedAfter).incrementAndGet()
            }
        })
        rig.registry.onConnected()
        val connecting = thread { rig.enableWithConsent("todo") }
        assertTrue(sending.await(5, TimeUnit.SECONDS))
        val revoking =
            thread {
                entered.set(true)
                rig.registry.stopAllRevoked()
            }
        assertTrue(waitFor(2_000) { refusedAfter.get() + sentAfter.get() >= 5 })
        release.countDown()
        connecting.join(5_000)
        revoking.join(5_000)
        assertEquals(0, sentAfter.get(), "requests left the phone after the revocation stop was entered")
    }

    @Test
    fun `the revocation stop from eight threads at once cuts egress once and stops each module once`() {
        val rig = QaRig()
        val modules = (1..20).map { rig.add(plain("mod$it")) }
        modules.forEach { rig.registry.enable(it.manifest.id) }
        rig.registry.onConnected()
        val go = CountDownLatch(1)
        val threads =
            (1..8).map {
                thread {
                    go.await()
                    rig.registry.stopAllRevoked()
                }
            }
        go.countDown()
        threads.forEach { it.join(10_000) }
        assertEquals(1, rig.http.refuseAllCalls)
        assertEquals(List(20) { 1 }, modules.map { it.stops })
        assertFalse(rig.registry.statuses.any { it.state == ModuleState.RUNNING })
    }

    private fun QaRig.enableOnlineWithConsent(module: ScriptedModule) {
        check(module.manifest.networkHosts.isNotEmpty())
        val ask = registry.enable(module.manifest.id)
        check(ask is Change.NeedsConsent)
        registry.onConnected()
        registry.grantConsent(module.manifest.id, FakeToken(ask.request))
    }

    private fun waitFor(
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
