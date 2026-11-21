// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Consent tokens: one request, one use; replay, stale requests, a mutated request, and what `restore` trusts. */
class RegistryConsentReplayTest {
    private val host = "api.example.com"

    @Test
    fun `request serials never repeat across modules and enable cycles`() {
        val rig = QaRig()
        listOf("weather", "news", "todo").forEach { rig.add(withHosts(it, host)) }
        val serials = mutableListOf<Long>()
        repeat(100) {
            listOf("weather", "news", "todo").forEach { id ->
                serials += assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable(id)).request.serial
                rig.registry.disable(id)
            }
        }
        assertEquals(300, serials.toSet().size)
        assertEquals(serials.sorted(), serials)
    }

    @Test
    fun `the port is asked about the very request the phone was shown, with id, version and delta`() {
        val seen = mutableListOf<ConsentRequest>()
        val registry = registryOver { r, _ -> seen.add(r) }
        registry.register(ScriptedModule(withHosts("weather", host).copy(version = "999999999.999999999.999999999")))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, registry.enable("weather"))
        registry.grantConsent("weather", object : ConsentToken {})
        assertEquals(listOf(ask.request), seen)
        assertEquals("weather", ask.request.id)
        assertEquals("999999999.999999999.999999999", ask.request.version)
        assertEquals(Grant(emptySet(), setOf(host)), ask.request.delta)
    }

    @Test
    fun `two enables in a row leave one open request, only the latest token opens it`() {
        val rig = QaRig()
        rig.add(withHosts("weather", host))
        val first = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        val second = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        assertTrue(second.request.serial > first.request.serial)
        val refused = Change.Refused(Refusal.CONSENT_REFUSED)
        assertEquals(refused, rig.registry.grantConsent("weather", FakeToken(first.request)))
        assertEquals(ModuleState.PENDING_CONSENT, rig.state("weather"))
        val applied = Change.Applied(ModuleState.ENABLED)
        assertEquals(applied, rig.registry.grantConsent("weather", FakeToken(second.request)))
    }

    @Test
    fun `a port that ignores the serial accepts an old token - the replay duty is the port's`() {
        val seen = mutableListOf<ConsentRequest>()
        val registry =
            registryOver { r, t ->
                seen.add(r)
                (t as FakeToken).request.id == r.id
            }
        registry.register(ScriptedModule(withHosts("weather", host)))
        val first = assertInstanceOf(Change.NeedsConsent::class.java, registry.enable("weather"))
        registry.grantConsent("weather", FakeToken(first.request))
        registry.disable("weather")
        registry.enable("weather")
        val replay = registry.grantConsent("weather", FakeToken(first.request))
        assertEquals(Change.Applied(ModuleState.ENABLED), replay)
        assertEquals(2, seen.map { it.serial }.toSet().size)
    }

    @Test
    @Suppress("UNCHECKED_CAST") // reason: the attack casts the returned read-only collections back to mutable ones
    fun `changing the delta of the returned request cannot widen what is granted`() {
        val rig = QaRig()
        rig.add(withHosts("weather", host))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        runCatching { (ask.request.delta.hosts as MutableSet<String>).add("evil.example.org") }
        runCatching { (ask.requires as MutableList<String>).add("clock") }
        rig.registry.grantConsent("weather", FakeToken(ask.request))
        assertEquals(
            setOf(host),
            rig.registry
                .status("weather")
                ?.granted
                ?.hosts,
        )
        assertEquals(setOf(host), rig.registry.allowedHosts())
    }

    @Test
    fun `a consent given while offline starts the module once on the next connect`() {
        val rig = QaRig()
        val weather = rig.add(withHosts("weather", host))
        rig.enableWithConsent("weather")
        assertEquals(0, weather.starts)
        rig.registry.onConnected()
        rig.registry.onConnected()
        assertEquals(1, weather.starts)
    }

    @Test
    fun `a link loss while a consent is open keeps the request open and starts nothing`() {
        val rig = QaRig()
        val weather = rig.add(withHosts("weather", host))
        rig.registry.onConnected()
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        rig.registry.onDisconnected()
        rig.registry.onConnected()
        assertEquals(0, weather.starts)
        assertEquals(ModuleState.PENDING_CONSENT, rig.state("weather"))
        assertEquals(Change.Applied(ModuleState.RUNNING), rig.registry.grantConsent("weather", FakeToken(ask.request)))
    }

    @Test
    fun `restore closes an open request, its token is refused afterwards`() {
        val rig = QaRig()
        rig.add(withHosts("weather", host))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        rig.registry.restore("weather", Grant(emptySet(), setOf(host)))
        val gone = Change.Refused(Refusal.NO_PENDING_CONSENT)
        assertEquals(gone, rig.registry.grantConsent("weather", FakeToken(ask.request)))
    }

    @Test
    fun `restore turns a module on without asking the port - it trusts the grant the caller passes`() {
        val rig = QaRig()
        val todo = rig.add(withPermissionAndHosts("todo", host, "geo.example.com"))
        val forged = Grant(setOf(PERMISSION), setOf(host, "geo.example.com"))
        assertEquals(Change.Applied(ModuleState.ENABLED), rig.registry.restore("todo", forged))
        rig.registry.onConnected()
        assertEquals(0, rig.consent.verifies)
        assertEquals(1, todo.starts)
        assertEquals(setOf(host, "geo.example.com"), rig.registry.allowedHosts())
    }

    @Test
    fun `restore after a disable brings the module back on without asking again`() {
        val rig = QaRig()
        rig.add(withHosts("weather", host))
        rig.enableWithConsent("weather")
        rig.registry.disable("weather")
        assertTrue(rig.registry.restore("weather", Grant(emptySet(), setOf(host))) is Change.Applied)
        assertEquals(1, rig.consent.verifies)
    }

    @Test
    fun `a new version that adds one host asks for that host only and grants nothing before the consent`() {
        val rig = QaRig()
        rig.add(withPermissionAndHosts("todo", host, "sync.example.com"))
        val saved = Grant(setOf(PERMISSION), setOf(host))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.restore("todo", saved))
        assertEquals(Grant(emptySet(), setOf("sync.example.com")), ask.delta)
        assertEquals(emptySet<String>(), rig.registry.allowedHosts())
        assertEquals(Grant.NONE, rig.registry.status("todo")?.granted)
        rig.registry.grantConsent("todo", FakeToken(ask.request))
        assertEquals(setOf(host, "sync.example.com"), rig.registry.allowedHosts())
    }

    private companion object {
        const val PERMISSION = "android.permission.ACCESS_COARSE_LOCATION"
    }
}
