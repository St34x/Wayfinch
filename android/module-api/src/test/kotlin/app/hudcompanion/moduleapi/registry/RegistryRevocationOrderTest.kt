// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.HostRefusedException
import app.hudcompanion.moduleapi.HttpPort
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The order and the reach of `stopAllRevoked()`: egress first, each running module once, every state handled. */
class RegistryRevocationOrderTest {
    @Test
    fun `egress is cut before the first module stop runs`() {
        val rig = QaRig()
        rig.add(plain("clock"), onStop = { rig.log.add("stop clock") })
        rig.add(withHosts("weather", "api.example.com"), onStop = { rig.log.add("stop weather") })
        rig.registry.enable("clock")
        rig.enableWithConsent("weather")
        rig.registry.onConnected()
        rig.registry.stopAllRevoked()
        assertEquals(listOf("refuseAll", "stop clock", "stop weather"), rig.log.all())
    }

    @Test
    fun `a stop that still tries to send is refused by the cut port, the resolver never sees it`() {
        val rig = QaRig()
        var seen: Result<*>? = null
        var port: HttpPort? = null
        rig.add(withHosts("weather", "api.example.com"), onStart = { port = it.http }, onStop = {
            seen = runCatching { port?.get("api.example.com", "/last-words") }
        })
        rig.enableWithConsent("weather")
        rig.registry.onConnected()
        assertEquals(200, port?.get("api.example.com", "/v1")?.status)
        rig.registry.stopAllRevoked()
        assertInstanceOf(HostRefusedException::class.java, seen?.exceptionOrNull())
        assertEquals(1, rig.http.inner.resolverCalls)
    }

    @Test
    fun `each state ends where the stop puts it and only the running module gets a stop call`() {
        val expected =
            mapOf(
                ModuleState.DISABLED to Pair(ModuleState.DISABLED, 0),
                ModuleState.PENDING_CONSENT to Pair(ModuleState.DISABLED, 0),
                ModuleState.ENABLED to Pair(ModuleState.STOPPED, 0),
                ModuleState.RUNNING to Pair(ModuleState.STOPPED, 1),
                ModuleState.STOPPED to Pair(ModuleState.STOPPED, 1),
            )
        for ((from, want) in expected) {
            val rig = QaRig()
            val weather = rig.add(withHosts("weather", "api.example.com"))
            reach(rig, from)
            assertEquals(from, rig.state("weather"))
            rig.registry.stopAllRevoked()
            assertEquals(want.first, rig.state("weather"), "from $from")
            assertEquals(want.second, weather.stops, "stop calls from $from")
            assertEquals(emptySet<String>(), rig.registry.allowedHosts(), "from $from")
        }
    }

    @Test
    fun `a module registered after the stop can be listed and disabled but never switched on`() {
        val rig = QaRig()
        rig.registry.stopAllRevoked()
        val late = rig.add(plain("clock"))
        assertEquals(Change.Refused(Refusal.REVOKED), rig.registry.enable("clock"))
        assertEquals(Change.Refused(Refusal.REVOKED), rig.registry.restore("clock", Grant.NONE))
        rig.registry.onConnected()
        assertEquals(0, late.starts)
        assertEquals(Change.Applied(ModuleState.DISABLED), rig.registry.disable("clock"))
    }

    @Test
    fun `a session end before the stop leaves nothing to stop twice`() {
        val rig = QaRig()
        val clock = rig.add(plain("clock"))
        rig.registry.enable("clock")
        rig.registry.onConnected()
        rig.registry.onDisconnected()
        rig.registry.stopAllRevoked()
        assertEquals(1, clock.stops)
        assertEquals(1, rig.http.refuseAllCalls)
    }

    @Test
    fun `two hundred running modules are each stopped once and egress is cut once`() {
        val rig = QaRig()
        val modules = (1..200).map { rig.add(plain("mod$it")) }
        modules.forEach { rig.registry.enable(it.manifest.id) }
        rig.registry.onConnected()
        rig.registry.stopAllRevoked()
        rig.registry.stopAllRevoked()
        assertEquals(List(200) { 1 }, modules.map { it.stops })
        assertEquals(1, rig.http.refuseAllCalls)
    }

    @Test
    fun `a refused token for a request that was open at the stop stays refused and the module stays disabled`() {
        val rig = QaRig()
        rig.add(withHosts("weather", "api.example.com"))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        rig.registry.stopAllRevoked()
        repeat(3) {
            assertEquals(Change.Refused(Refusal.REVOKED), rig.registry.grantConsent("weather", FakeToken(ask.request)))
        }
        assertEquals(0, rig.consent.verifies)
        assertEquals(ModuleState.DISABLED, rig.state("weather"))
    }

    @Test
    fun `a refuseAll that threw is tried again by the next revocation stop`() {
        val rig = QaRig()
        rig.add(plain("clock"))
        rig.registry.enable("clock")
        rig.http.failRefuseAll = true
        runCatching { rig.registry.stopAllRevoked() }
        rig.http.failRefuseAll = false
        rig.registry.stopAllRevoked()
        assertTrue(rig.http.refuseAllCalls >= 2, "egress still open: refuseAll was called ${rig.http.refuseAllCalls}x")
    }

    /** Brings `weather` into [target]. */
    private fun reach(
        rig: QaRig,
        target: ModuleState,
    ) {
        when (target) {
            ModuleState.DISABLED -> {
                Unit
            }

            ModuleState.PENDING_CONSENT -> {
                rig.registry.enable("weather")
            }

            ModuleState.ENABLED -> {
                rig.enableWithConsent("weather")
            }

            ModuleState.RUNNING -> {
                rig.registry.onConnected()
                rig.enableWithConsent("weather")
            }

            ModuleState.STOPPED -> {
                rig.registry.onConnected()
                rig.enableWithConsent("weather")
                rig.registry.onDisconnected()
            }
        }
    }
}
