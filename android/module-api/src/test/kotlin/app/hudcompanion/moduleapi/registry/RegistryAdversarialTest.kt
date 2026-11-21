// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.ManifestRule
import app.hudcompanion.moduleapi.Module
import app.hudcompanion.moduleapi.ModuleContext
import app.hudcompanion.moduleapi.ModuleManifest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Unknown and forged ids, duplicates, skill namespace clashes and manifests that change after registration. */
class RegistryAdversarialTest {
    @ParameterizedTest
    @ValueSource(strings = ["", "nope", "Clock", "clock ", " clock", "c\u0430lock", "clock\u0000", "CLOCK", "clock-"])
    fun `an id the registry does not hold is refused by every call and changes nothing`(id: String) {
        val rig = RegistryRig()
        val clock = rig.add(plain("clock"))
        rig.session.connect()
        val unknown = Change.Refused(Refusal.UNKNOWN_MODULE)
        assertEquals(unknown, rig.registry.enable(id))
        assertEquals(unknown, rig.registry.restore(id, Grant(emptySet(), setOf("api.example.com"))))
        assertEquals(unknown, rig.registry.grantConsent(id, object : ConsentToken {}))
        assertEquals(unknown, rig.registry.disable(id))
        assertEquals(listOf(ModuleState.DISABLED), rig.registry.statuses.map { it.state })
        assertEquals(0, clock.starts)
        assertEquals(emptySet<String>(), rig.registry.allowedHosts())
    }

    @ParameterizedTest
    @ValueSource(strings = ["Clock", "c\u0430lock", "clock ", "-clock", "x", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"])
    fun `a forged id is refused at registration with the manifest errors`(id: String) {
        val rig = RegistryRig()
        val result = rig.registry.register(CountingModule(plain("clock").copy(id = id)))
        val refused = assertInstanceOf(Change.Refused::class.java, result)
        assertEquals(Refusal.INVALID_MANIFEST, refused.refusal)
        assertTrue(refused.errors.any { it.rule == ManifestRule.ID_FORMAT }, refused.errors.toString())
        assertEquals(emptyList<ModuleStatus>(), rig.registry.statuses)
    }

    @Test
    fun `an invalid manifest is refused - a wildcard host never reaches the allowlist`() {
        val rig = RegistryRig()
        val result = rig.registry.register(CountingModule(withHosts("weather", "*.example.com")))
        assertEquals(Refusal.INVALID_MANIFEST, assertInstanceOf(Change.Refused::class.java, result).refusal)
        assertEquals(Change.Refused(Refusal.UNKNOWN_MODULE), rig.registry.enable("weather"))
    }

    @Test
    fun `a second module with a registered id is refused, the same instance too, the first one is kept`() {
        val rig = RegistryRig()
        val first = rig.add(plain("clock"))
        val impostor = CountingModule(withHosts("clock", "api.example.com"))
        assertEquals(Change.Refused(Refusal.DUPLICATE_ID), rig.registry.register(impostor))
        assertEquals(Change.Refused(Refusal.DUPLICATE_ID), rig.registry.register(first))
        assertEquals(Change.Applied(ModuleState.ENABLED), rig.registry.enable("clock"))
        rig.session.connect()
        assertEquals(listOf(1, 0), listOf(first.starts, impostor.starts))
        assertEquals(emptySet<String>(), rig.registry.allowedHosts())
    }

    @Test
    fun `two modules claiming one skill namespace - the second is refused`() {
        val rig = RegistryRig()
        rig.add(plain("notes").copy(skills = listOf("notes", "memo")))
        val clash = CountingModule(plain("jotter").copy(skills = listOf("lists", "memo")))
        assertEquals(Change.Refused(Refusal.SKILL_CLAIMED), rig.registry.register(clash))
        assertEquals(1, rig.registry.statuses.size)
        val other = CountingModule(plain("lists").copy(skills = listOf("lists")))
        assertEquals(Change.Applied(ModuleState.DISABLED), rig.registry.register(other))
    }

    @Test
    fun `a module that changes its manifest after registration changes nothing the registry decided`() {
        val rig = RegistryRig()
        val shifty = ShiftyModule(plain("clock"), withHosts("clock", "evil.example.org"))
        assertEquals(Change.Applied(ModuleState.DISABLED), rig.registry.register(shifty))
        assertEquals(Change.Applied(ModuleState.ENABLED), rig.registry.enable("clock"))
        rig.session.connect()
        assertEquals(emptySet<String>(), rig.registry.allowedHosts())
        assertEquals(emptyList<String>(), rig.manifestsSeen.single().networkHosts)
        assertEquals(1, shifty.manifestReads)
    }

    @Test
    fun `lists changed in place after registration, or in a returned status, change nothing`() {
        val rig = RegistryRig()
        val hosts = mutableListOf("api.example.com")
        val keys = mutableMapOf("api.example.com" to "reason_host")
        rig.add(plain("weather").copy(networkHosts = hosts, hostReasonKeys = keys))
        hosts += "evil.example.org"
        keys["evil.example.org"] = "reason_host"
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        assertEquals(setOf("api.example.com"), ask.delta.hosts)
        rig.registry.grantConsent("weather", FakeToken(ask.request))
        @Suppress("UNCHECKED_CAST") // reason: the attack casts the returned read-only list back to a mutable one
        val leaked =
            rig.registry
                .status("weather")
                ?.manifest
                ?.networkHosts as? MutableList<String>
        runCatching { leaked?.add("evil.example.org") }
        assertEquals(setOf("api.example.com"), rig.registry.allowedHosts())
        assertEquals(
            listOf("api.example.com"),
            rig.registry
                .status("weather")
                ?.manifest
                ?.networkHosts,
        )
    }

    @Test
    fun `restore cannot be fed a grant that a later mutation widens`() {
        val rig = RegistryRig()
        rig.add(withHosts("weather", "api.example.com", "geo.example.com"))
        val hosts = mutableSetOf("api.example.com")
        val restored = rig.registry.restore("weather", Grant(emptySet(), hosts))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, restored)
        hosts += "geo.example.com"
        assertEquals(setOf("geo.example.com"), ask.delta.hosts)
        assertEquals(ModuleState.PENDING_CONSENT, rig.state("weather"))
    }

    /** Returns [first] on the first read of [manifest] and [later] on every read after it. */
    private class ShiftyModule(
        private val first: ModuleManifest,
        private val later: ModuleManifest,
    ) : Module {
        var manifestReads = 0

        override val manifest: ModuleManifest
            get() = if (manifestReads++ == 0) first else later

        override fun start(ctx: ModuleContext) = Unit

        override fun stop() = Unit
    }
}
