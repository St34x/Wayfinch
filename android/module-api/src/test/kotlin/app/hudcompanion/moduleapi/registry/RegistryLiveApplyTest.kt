// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.Region
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Test

/** Live apply (Delta 2026-10-16): on and off at once with a session up, stored and applied once without one. */
class RegistryLiveApplyTest {
    @Test
    fun `offline enable, disable, enable ends on and starts once at the connect`() {
        val rig = QaRig()
        val clock = rig.add(plain("clock"))
        rig.registry.enable("clock")
        rig.registry.disable("clock")
        rig.registry.enable("clock")
        rig.registry.onConnected()
        assertEquals(listOf(1, 0), listOf(clock.starts, clock.stops))
    }

    @Test
    fun `a change made after a session end is stored and starts nothing until the next connect`() {
        val rig = QaRig()
        val clock = rig.add(plain("clock"))
        val date = rig.add(plain("date"))
        rig.registry.enable("clock")
        rig.registry.onConnected()
        rig.registry.onDisconnected()
        rig.registry.enable("date")
        assertEquals(listOf(1, 0), listOf(clock.starts, date.starts))
        rig.registry.onConnected()
        assertEquals(listOf(2, 1), listOf(clock.starts, date.starts))
    }

    @Test
    fun `a connect twice in a row starts nothing twice`() {
        val rig = QaRig()
        val clock = rig.add(plain("clock"))
        rig.registry.enable("clock")
        repeat(3) { rig.registry.onConnected() }
        assertEquals(1, clock.starts)
    }

    @Test
    fun `fifty switch-on and switch-off cycles with a session up start and stop fifty times`() {
        val rig = QaRig()
        val clock = rig.add(plain("clock"))
        rig.registry.onConnected()
        repeat(50) {
            rig.registry.enable("clock")
            rig.registry.disable("clock")
        }
        assertEquals(listOf(50, 50), listOf(clock.starts, clock.stops))
        assertEquals(ModuleState.DISABLED, rig.state("clock"))
        assertEquals(0, rig.http.refuseAllCalls)
    }

    @Test
    fun `a session end, an offline disable and a connect never start the module and never stop it again`() {
        val rig = QaRig()
        val clock = rig.add(plain("clock"))
        rig.registry.enable("clock")
        rig.registry.onConnected()
        rig.registry.onDisconnected()
        rig.registry.disable("clock")
        rig.registry.onConnected()
        assertEquals(listOf(1, 1), listOf(clock.starts, clock.stops))
    }

    @Test
    fun `a start that failed with a session up is not tried again by enable, the next connect tries`() {
        val rig = QaRig()
        val bad = rig.add(plain("clock"), onStart = { error("no") })
        rig.registry.onConnected()
        assertEquals(Change.Applied(ModuleState.STOPPED), rig.registry.enable("clock"))
        assertEquals(Change.Applied(ModuleState.STOPPED), rig.registry.enable("clock"))
        assertEquals(1, bad.starts)
        rig.registry.onDisconnected()
        rig.registry.onConnected()
        assertEquals(2, bad.starts)
    }

    @Test
    fun `a hundred enabled modules start once each in registration order at the connect`() {
        val rig = QaRig()
        val order = mutableListOf<String>()
        val ids = (1..100).map { "mod$it" }
        ids.forEach { id -> rig.add(plain(id), onStart = { order += id }) }
        ids.reversed().forEach { rig.registry.enable(it) }
        rig.registry.onConnected()
        assertEquals(ids, order)
    }

    @Test
    fun `every start gets its own context and its own copy of the manifest`() {
        val rig = QaRig()
        rig.add(plain("clock").copy(regions = listOf(Region.FACE)))
        rig.registry.enable("clock")
        rig.registry.onConnected()
        rig.registry.onDisconnected()
        rig.registry.onConnected()
        assertNotSame(rig.contextsSeen[0], rig.contextsSeen[1])
        assertNotSame(rig.manifestsSeen[0], rig.manifestsSeen[1])
    }

    @Test
    @Suppress("UNCHECKED_CAST") // reason: the attack casts the factory's read-only list back to a mutable one
    fun `a factory that changes the lists of its manifest copy changes nothing the registry holds`() {
        val rig = QaRig()
        rig.add(withHosts("weather", "api.example.com"))
        rig.registry.onConnected()
        rig.enableWithConsent("weather")
        val seen = rig.manifestsSeen.single()
        runCatching { (seen.networkHosts as MutableList<String>).add("evil.example.org") }
        runCatching { (seen.hostReasonKeys as MutableMap<String, String>)["evil.example.org"] = "r" }
        assertEquals(
            listOf("api.example.com"),
            rig.registry
                .status("weather")
                ?.manifest
                ?.networkHosts,
        )
        assertEquals(setOf("api.example.com"), rig.registry.allowedHosts())
        rig.registry.onDisconnected()
        rig.registry.onConnected()
        assertEquals(listOf("api.example.com"), rig.manifestsSeen.last().networkHosts)
    }
}
