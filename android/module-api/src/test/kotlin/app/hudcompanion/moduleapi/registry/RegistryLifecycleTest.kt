// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.RevocableHttpPort
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/** States, PQ5 and live apply (Delta 2026-10-16) with the fake session in place of `FakeGlasses`. */
class RegistryLifecycleTest {
    @Test
    fun `a registered module is disabled and a module without permission or host is on at once`() {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        assertEquals(ModuleState.DISABLED, rig.state("clock"))
        assertEquals(Change.Applied(ModuleState.ENABLED), rig.registry.enable("clock"))
        assertEquals(0, rig.consent.verifies)
        assertEquals(0, clock.starts)
    }

    @Test
    fun `with a session up, enable starts and disable stops at once, with no connect, reconnect or restart`() {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        val date = rig.add(plain("date"))
        rig.registry.enable("clock")
        rig.session.connect()
        assertEquals(1, clock.starts)
        assertEquals(Change.Applied(ModuleState.RUNNING), rig.registry.enable("date"))
        assertEquals(1, date.starts)
        assertEquals(Change.Applied(ModuleState.DISABLED), rig.registry.disable("date"))
        assertEquals(1, date.stops)
        // The other module was neither stopped nor started again; the session saw only the test's one connect.
        assertEquals(1, clock.starts)
        assertEquals(0, clock.stops)
        assertEquals(1, rig.session.connects)
        assertEquals(0, rig.session.disconnects)
        assertEquals(ModuleState.RUNNING, rig.state("clock"))
    }

    @Test
    fun `an offline enable is stored and applied exactly once on the next connect`() {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        assertEquals(Change.Applied(ModuleState.ENABLED), rig.registry.enable("clock"))
        assertEquals(0, clock.starts)
        rig.session.connect()
        rig.session.connect()
        rig.registry.enable("clock")
        assertEquals(1, clock.starts)
        assertEquals(ModuleState.RUNNING, rig.state("clock"))
    }

    @Test
    fun `an offline disable of a stored enable is applied too - the module never starts`() {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        rig.registry.enable("clock")
        rig.registry.disable("clock")
        rig.session.connect()
        assertEquals(0, clock.starts)
        assertEquals(0, clock.stops)
    }

    @Test
    fun `a session end stops running modules once, the next connect starts them once`() {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        rig.registry.enable("clock")
        rig.session.connect()
        rig.session.disconnect()
        rig.session.disconnect()
        assertEquals(ModuleState.STOPPED, rig.state("clock"))
        assertEquals(1, clock.stops)
        rig.session.connect()
        assertEquals(2, clock.starts)
        assertEquals(ModuleState.RUNNING, rig.state("clock"))
    }

    @Test
    fun `a session end is not a revocation - egress stays, enable still works`() {
        val rig = RegistryRig()
        rig.add(plain("clock"))
        rig.add(plain("date"))
        rig.registry.enable("clock")
        rig.session.connect()
        rig.session.disconnect()
        assertEquals(0, rig.http.refuseAllCalls)
        assertFalse(rig.registry.revoked)
        assertEquals(Change.Applied(ModuleState.ENABLED), rig.registry.enable("date"))
        rig.session.connect()
        assertEquals(ModuleState.RUNNING, rig.state("date"))
    }

    @ParameterizedTest
    @EnumSource(ModuleState::class)
    fun `disable succeeds from every state and never asks for consent`(from: ModuleState) {
        val rig = RegistryRig()
        val weather = rig.add(withHosts("weather", "api.example.com"))
        reach(rig, from)
        assertEquals(from, rig.state("weather"))
        val verifies = rig.consent.verifies
        assertEquals(Change.Applied(ModuleState.DISABLED), rig.registry.disable("weather"))
        assertEquals(verifies, rig.consent.verifies)
        assertEquals(ModuleState.DISABLED, rig.state("weather"))
        assertEquals(Grant.NONE, rig.registry.status("weather")?.granted)
        assertEquals(if (from == ModuleState.RUNNING) 1 else 0, weather.stops - stopsBefore(from))
    }

    @Test
    fun `a module gets the core's HTTP port only as a plain HttpPort`() {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        rig.registry.enable("clock")
        rig.session.connect()
        val given = clock.contexts.single().http
        assertFalse(given is RevocableHttpPort)
        assertFalse(rig.httpSeen.any { it is RevocableHttpPort })
    }

    @Test
    fun `a throwing start leaves the module stopped with stop called, and the next connect tries again`() {
        val rig = RegistryRig()
        val bad = CountingModule(plain("clock"), failStart = true)
        rig.registry.register(bad)
        rig.registry.enable("clock")
        rig.session.connect()
        assertEquals(ModuleState.STOPPED, rig.state("clock"))
        assertEquals(1, bad.stops)
        rig.session.disconnect()
        rig.session.connect()
        assertEquals(2, bad.starts)
    }

    private fun stopsBefore(from: ModuleState): Int = if (from == ModuleState.STOPPED) 1 else 0

    /** Brings `weather` into [target]. */
    private fun reach(
        rig: RegistryRig,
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
                rig.session.connect()
                rig.enableWithConsent("weather")
            }

            ModuleState.STOPPED -> {
                rig.session.connect()
                rig.enableWithConsent("weather")
                rig.session.disconnect()
            }
        }
    }
}
