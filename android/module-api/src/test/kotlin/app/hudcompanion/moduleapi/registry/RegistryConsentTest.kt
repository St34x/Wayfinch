// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The widening gate (widening needs consent; PQ5 on at once, PQ10 asks every time) and SAT-DT-155c-01. */
class RegistryConsentTest {
    private val location = "android.permission.ACCESS_COARSE_LOCATION"

    @Test
    fun `a module with a host asks, and nothing changes until the consent`() {
        val rig = RegistryRig()
        rig.session.connect()
        val weather = rig.add(withHosts("weather", "api.example.com"))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        assertEquals(Grant(emptySet(), setOf("api.example.com")), ask.delta)
        assertEquals(ModuleState.PENDING_CONSENT, rig.state("weather"))
        assertEquals(0, weather.starts)
        assertEquals(emptySet<String>(), rig.registry.allowedHosts())
        assertEquals(Grant.NONE, rig.registry.status("weather")?.granted)
        assertEquals(0, rig.consent.verifies)
        assertEquals(Change.Applied(ModuleState.RUNNING), rig.registry.grantConsent("weather", FakeToken(ask.request)))
        assertEquals(1, weather.starts)
        assertEquals(setOf("api.example.com"), rig.registry.allowedHosts())
    }

    @Test
    fun `a module with a permission asks too`() {
        val rig = RegistryRig()
        rig.add(withPermission("steps", location))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("steps"))
        assertEquals(Grant(setOf(location), emptySet()), ask.delta)
    }

    @Test
    fun `SAT-DT-155c-01 a copy of the todo manifest with one host asks and changes nothing`() {
        val rig = RegistryRig()
        rig.session.connect()
        val todo = rig.add(withHosts("todo", "api.example.com"))
        val before = rig.registry.statuses
        assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("todo"))
        assertEquals(0, todo.starts)
        assertEquals(emptySet<String>(), rig.registry.allowedHosts())
        assertEquals(before.map { it.copy(state = ModuleState.PENDING_CONSENT) }, rig.registry.statuses)
    }

    @Test
    fun `re-enabling asks every time (PQ10), and the old consent does not open the new request`() {
        val rig = RegistryRig()
        rig.session.connect()
        val weather = rig.add(withHosts("weather", "api.example.com"))
        val first = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        rig.registry.grantConsent("weather", FakeToken(first.request))
        rig.registry.disable("weather")
        val second = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        assertTrue(second.request.serial != first.request.serial)
        assertEquals(ModuleState.PENDING_CONSENT, rig.state("weather"))
        assertEquals(1, weather.starts)
        val replay = rig.registry.grantConsent("weather", FakeToken(first.request))
        assertEquals(Change.Refused(Refusal.CONSENT_REFUSED), replay)
        assertEquals(1, weather.starts)
        assertEquals(ModuleState.PENDING_CONSENT, rig.state("weather"))
    }

    @Test
    fun `a refused consent changes nothing and a consent for another module is refused`() {
        val rig = RegistryRig()
        rig.session.connect()
        val weather = rig.add(withHosts("weather", "api.example.com"))
        rig.add(withHosts("news", "api.example.com"))
        val news = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("news"))
        rig.registry.enable("weather")
        val wrong = rig.registry.grantConsent("weather", FakeToken(news.request))
        assertEquals(Change.Refused(Refusal.CONSENT_REFUSED), wrong)
        val forged = rig.registry.grantConsent("weather", object : ConsentToken {})
        assertEquals(Change.Refused(Refusal.CONSENT_REFUSED), forged)
        assertEquals(0, weather.starts)
        assertEquals(ModuleState.PENDING_CONSENT, rig.state("weather"))
        assertEquals(emptySet<String>(), rig.registry.allowedHosts())
    }

    @Test
    fun `a used consent cannot be used again, and a consent with no request open is refused`() {
        val rig = RegistryRig()
        rig.add(withHosts("weather", "api.example.com"))
        val noRequest = rig.registry.grantConsent("weather", object : ConsentToken {})
        assertEquals(Change.Refused(Refusal.NO_PENDING_CONSENT), noRequest)
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        rig.registry.grantConsent("weather", FakeToken(ask.request))
        val again = rig.registry.grantConsent("weather", FakeToken(ask.request))
        assertEquals(Change.Refused(Refusal.NO_PENDING_CONSENT), again)
    }

    @Test
    fun `a throwing consent port is a refusal`() {
        val rig = RegistryRig()
        rig.add(withHosts("weather", "api.example.com"))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        rig.consent.onVerify = { error("port down") }
        val result = rig.registry.grantConsent("weather", FakeToken(ask.request))
        assertEquals(Change.Refused(Refusal.CONSENT_REFUSED), result)
        assertEquals(ModuleState.PENDING_CONSENT, rig.state("weather"))
    }

    @Test
    fun `a consent port that disables the module while it verifies does not switch it on`() {
        val rig = RegistryRig()
        rig.session.connect()
        val weather = rig.add(withHosts("weather", "api.example.com"))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        rig.consent.onVerify = { rig.registry.disable("weather") }
        val result = rig.registry.grantConsent("weather", FakeToken(ask.request))
        assertEquals(Change.Refused(Refusal.NO_PENDING_CONSENT), result)
        assertEquals(ModuleState.DISABLED, rig.state("weather"))
        assertEquals(0, weather.starts)
    }

    @Test
    fun `restore with the same grant is on at once, a new version that adds a host asks for the difference only`() {
        val rig = RegistryRig()
        rig.add(withHosts("weather", "api.example.com", "geo.example.com"))
        rig.add(withHosts("news", "api.example.com"))
        val granted = Grant(emptySet(), setOf("api.example.com"))
        assertEquals(Change.Applied(ModuleState.ENABLED), rig.registry.restore("news", granted))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.restore("weather", granted))
        assertEquals(Grant(emptySet(), setOf("geo.example.com")), ask.delta)
        assertEquals(ModuleState.PENDING_CONSENT, rig.state("weather"))
        assertEquals(setOf("api.example.com"), rig.registry.allowedHosts())
        assertEquals(0, rig.consent.verifies)
    }

    @Test
    fun `restore of a narrower manifest is on at once and grants only what it declares`() {
        val rig = RegistryRig()
        rig.add(withHosts("weather", "api.example.com"))
        val broad = Grant(setOf(location), setOf("api.example.com", "old.example.com"))
        assertEquals(Change.Applied(ModuleState.ENABLED), rig.registry.restore("weather", broad))
        assertEquals(Grant(emptySet(), setOf("api.example.com")), rig.registry.status("weather")?.granted)
        assertEquals(setOf("api.example.com"), rig.registry.allowedHosts())
    }

    @Test
    fun `requires - a missing or disabled module is refused, an enabled one is fine and shown in the request`() {
        val rig = RegistryRig()
        rig.add(withHosts("weather", "api.example.com").copy(requires = listOf("clock")))
        assertEquals(Change.Refused(Refusal.REQUIRES_MISSING), rig.registry.enable("weather"))
        rig.add(plain("clock"))
        assertEquals(Change.Refused(Refusal.REQUIRES_MISSING), rig.registry.enable("weather"))
        assertEquals(ModuleState.DISABLED, rig.state("weather"))
        rig.registry.enable("clock")
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        assertEquals(listOf("clock"), ask.requires)
        rig.registry.disable("clock")
        val late = rig.registry.grantConsent("weather", FakeToken(ask.request))
        assertEquals(Change.Refused(Refusal.REQUIRES_MISSING), late)
        assertEquals(ModuleState.PENDING_CONSENT, rig.state("weather"))
    }
}
