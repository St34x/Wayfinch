// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.HostRefusedException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** `stopAllRevoked()` (T1.155 change 2026-10-07): one-way, every running module stopped once, egress cut. */
class RegistryRevocationTest {
    @Test
    fun `every running module's stop runs once, refuseAll once, the open connection is closed`() {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        val weather = rig.add(withHosts("weather", "api.example.com"))
        val date = rig.add(plain("date"))
        rig.session.connect()
        rig.registry.enable("clock")
        rig.enableWithConsent("weather")
        rig.registry.stopAllRevoked()
        rig.registry.stopAllRevoked()
        assertEquals(listOf(1, 1, 0), listOf(clock.stops, weather.stops, date.stops))
        assertEquals(1, rig.http.refuseAllCalls)
        assertFalse(rig.http.openConnection)
        assertTrue(rig.registry.revoked)
        assertEquals(ModuleState.STOPPED, rig.state("clock"))
    }

    @Test
    fun `after the stop a request to a declared host fails before the resolver`() {
        val rig = RegistryRig()
        val weather = rig.add(withHosts("weather", "api.example.com"))
        rig.session.connect()
        rig.enableWithConsent("weather")
        val port = weather.contexts.single().http
        assertEquals(200, port.get("api.example.com", "/v1").status)
        rig.registry.stopAllRevoked()
        assertThrows(HostRefusedException::class.java) { port.get("api.example.com", "/v1") }
        assertEquals(1, rig.http.inner.resolverCalls)
        assertEquals(emptySet<String>(), rig.registry.allowedHosts())
    }

    @Test
    fun `enable, restore, consent and a new session start nothing after the stop`() {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        val date = rig.add(plain("date"))
        val weather = rig.add(withHosts("weather", "api.example.com"))
        rig.registry.enable("clock")
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        rig.registry.stopAllRevoked()
        val refused = Change.Refused(Refusal.REVOKED)
        assertEquals(refused, rig.registry.enable("date"))
        assertEquals(refused, rig.registry.enable("clock"))
        assertEquals(refused, rig.registry.restore("date", Grant.NONE))
        assertEquals(refused, rig.registry.grantConsent("weather", FakeToken(ask.request)))
        rig.session.connect()
        rig.session.disconnect()
        rig.session.connect()
        assertEquals(listOf(0, 0, 0), listOf(clock.starts, date.starts, weather.starts))
        assertEquals(ModuleState.DISABLED, rig.state("weather"))
    }

    @Test
    fun `disable still works after the stop and a disabled module stays off`() {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        rig.registry.enable("clock")
        rig.session.connect()
        rig.registry.stopAllRevoked()
        assertEquals(Change.Applied(ModuleState.DISABLED), rig.registry.disable("clock"))
        assertEquals(Change.Refused(Refusal.REVOKED), rig.registry.enable("clock"))
        assertEquals(1, clock.stops)
    }

    @Test
    fun `a throwing stop is caught and the next module is still stopped`() {
        val rig = RegistryRig()
        val bad = CountingModule(plain("clock"), failStop = true)
        rig.registry.register(bad)
        val date = rig.add(plain("date"))
        rig.registry.enable("clock")
        rig.registry.enable("date")
        rig.session.connect()
        rig.registry.stopAllRevoked()
        assertEquals(listOf(1, 1), listOf(bad.stops, date.stops))
        assertEquals(1, rig.http.refuseAllCalls)
    }

    @Test
    fun `a throwing refuseAll still stops every module and is reported`() {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        rig.registry.enable("clock")
        rig.session.connect()
        rig.http.failRefuseAll = true
        assertThrows(IllegalStateException::class.java) { rig.registry.stopAllRevoked() }
        assertEquals(1, clock.stops)
        assertEquals(Change.Refused(Refusal.REVOKED), rig.registry.enable("clock"))
    }

    @Test
    fun `a link loss without the stop changes nothing`() {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        rig.registry.enable("clock")
        rig.session.connect()
        rig.session.disconnect()
        rig.session.connect()
        assertEquals(0, rig.http.refuseAllCalls)
        assertTrue(rig.http.openConnection)
        assertFalse(rig.registry.revoked)
        assertEquals(ModuleState.RUNNING, rig.state("clock"))
        assertEquals(Change.Applied(ModuleState.DISABLED), rig.registry.disable("clock"))
        assertEquals(Change.Applied(ModuleState.RUNNING), rig.registry.enable("clock"))
    }
}
