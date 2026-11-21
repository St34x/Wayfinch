// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** `requires`: checked when a module is switched on, not afterwards (dev flag b), and never satisfied by a cycle. */
class RegistryRequiresTest {
    private fun QaRig.pair(): Pair<ScriptedModule, ScriptedModule> {
        val base = add(plain("clock"))
        val dependent = add(plain("alarm").copy(requires = listOf("clock")))
        registry.enable("clock")
        registry.enable("alarm")
        registry.onConnected()
        return base to dependent
    }

    @Test
    fun `disabling a required module does not stop its dependents - they keep running (dev flag b)`() {
        val rig = QaRig()
        val (base, dependent) = rig.pair()
        rig.registry.disable("clock")
        assertEquals(1, base.stops)
        assertEquals(ModuleState.RUNNING, rig.state("alarm"))
        assertEquals(0, dependent.stops)
    }

    @Test
    fun `a dependent whose required module went off still starts on every connect, but cannot be switched on again`() {
        val rig = QaRig()
        val (_, dependent) = rig.pair()
        rig.registry.disable("clock")
        rig.registry.onDisconnected()
        rig.registry.onConnected()
        assertEquals(2, dependent.starts)
        rig.registry.disable("alarm")
        assertEquals(Change.Refused(Refusal.REQUIRES_MISSING), rig.registry.enable("alarm"))
    }

    @Test
    fun `a required module that is stopped by a session end still counts as on`() {
        val rig = QaRig()
        rig.add(plain("clock"))
        rig.add(plain("alarm").copy(requires = listOf("clock")))
        rig.registry.enable("clock")
        rig.registry.onConnected()
        rig.registry.onDisconnected()
        assertEquals(ModuleState.STOPPED, rig.state("clock"))
        assertEquals(Change.Applied(ModuleState.ENABLED), rig.registry.enable("alarm"))
    }

    @Test
    fun `restore in the wrong order refuses the dependent, the right order works`() {
        val rig = QaRig()
        rig.add(plain("alarm").copy(requires = listOf("clock")))
        rig.add(plain("clock"))
        assertEquals(Change.Refused(Refusal.REQUIRES_MISSING), rig.registry.restore("alarm", Grant.NONE))
        rig.registry.restore("clock", Grant.NONE)
        assertEquals(Change.Applied(ModuleState.ENABLED), rig.registry.restore("alarm", Grant.NONE))
    }

    @Test
    fun `two modules that require each other can never be switched on`() {
        val rig = QaRig()
        rig.add(plain("alarm").copy(requires = listOf("clock")))
        rig.add(plain("clock").copy(requires = listOf("alarm")))
        val refused = Change.Refused(Refusal.REQUIRES_MISSING)
        assertEquals(refused, rig.registry.enable("alarm"))
        assertEquals(refused, rig.registry.enable("clock"))
        assertEquals(listOf(ModuleState.DISABLED, ModuleState.DISABLED), rig.registry.statuses.map { it.state })
    }

    @Test
    fun `a required id with no shape rule is accepted at registration and simply never satisfied`() {
        val rig = QaRig()
        for ((index, odd) in listOf(" clock", "CLOCK", "clock\u0000", "", "c\u0430lock").withIndex()) {
            val id = "alarm$index"
            val result = rig.registry.register(ScriptedModule(plain(id).copy(requires = listOf(odd))))
            assertEquals(Change.Applied(ModuleState.DISABLED), result, "requires '$odd'")
            assertEquals(Change.Refused(Refusal.REQUIRES_MISSING), rig.registry.enable(id))
        }
    }

    @Test
    fun `a required module with a pending consent does not satisfy the dependent`() {
        val rig = QaRig()
        rig.add(withHosts("weather", "api.example.com"))
        rig.add(plain("alarm").copy(requires = listOf("weather")))
        assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        assertEquals(Change.Refused(Refusal.REQUIRES_MISSING), rig.registry.enable("alarm"))
    }
}
