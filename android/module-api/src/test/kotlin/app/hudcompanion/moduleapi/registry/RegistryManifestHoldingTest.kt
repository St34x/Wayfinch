// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.VALID
import app.hudcompanion.moduleapi.glance.GlanceSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

/** What the registry keeps of a manifest, and what a refused registration leaves behind. */
class RegistryManifestHoldingTest {
    private val glance = GlanceSpec(kind = "weather.temp", nameKey = "glance_weather_temp", minIntervalS = 3600)

    private fun ownLists() =
        VALID.copy(
            requires = ArrayList(),
            skills = ArrayList(listOf("forecast")),
            glances = ArrayList(listOf(glance)),
            permissions = ArrayList(VALID.permissions),
            reads = ArrayList(VALID.reads),
            networkHosts = ArrayList(VALID.networkHosts),
            regions = ArrayList(VALID.regions),
            input = ArrayList(VALID.input),
            permissionReasonKeys = HashMap(VALID.permissionReasonKeys),
            hostReasonKeys = HashMap(VALID.hostReasonKeys),
            readReasonKeys = HashMap(VALID.readReasonKeys),
        )

    @Test
    @Suppress("UNCHECKED_CAST") // reason: the attack casts the module's own read-only collections back to mutable ones
    fun `every list and map of a registered manifest is a copy the module can no longer change`() {
        val rig = QaRig()
        val mine = ownLists()
        rig.add(mine)
        val lists =
            listOf(mine.permissions, mine.reads, mine.networkHosts, mine.regions, mine.input, mine.skills, mine.glances)
        lists.forEach { (it as MutableList<Any?>).add("evil") }
        val maps = listOf(mine.permissionReasonKeys, mine.hostReasonKeys, mine.readReasonKeys)
        maps.forEach { (it as MutableMap<String, String>)["evil"] = "evil" }
        assertEquals(ownLists(), rig.registry.status("weather")?.manifest)
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        assertEquals(Grant(setOf(PERMISSION), setOf("api.example.com")), ask.delta)
    }

    @Test
    fun `a refused registration claims no skill namespace and no id`() {
        val rig = QaRig()
        rig.add(plain("clock").copy(skills = listOf("time")))
        val wildcard = withHosts("weather", "*.example.com").copy(skills = listOf("forecast"))
        assertInstanceOf(Change.Refused::class.java, rig.registry.register(ScriptedModule(wildcard)))
        val clash = plain("clock").copy(skills = listOf("fresh"))
        assertEquals(Change.Refused(Refusal.DUPLICATE_ID), rig.registry.register(ScriptedModule(clash)))
        val skillClash = plain("alarm").copy(skills = listOf("fresh", "time"))
        assertEquals(Change.Refused(Refusal.SKILL_CLAIMED), rig.registry.register(ScriptedModule(skillClash)))
        val third = plain("lists").copy(skills = listOf("forecast", "fresh"))
        assertEquals(Change.Applied(ModuleState.DISABLED), rig.registry.register(ScriptedModule(third)))
        assertEquals(listOf("clock", "lists"), rig.registry.statuses.map { it.manifest.id })
    }

    @Test
    fun `thirty hosts are all listed in the request and all granted by one consent`() {
        val rig = QaRig()
        val hosts = (1..30).map { "h$it.example.com" }
        rig.add(withHosts("weather", *hosts.toTypedArray()))
        val ask = assertInstanceOf(Change.NeedsConsent::class.java, rig.registry.enable("weather"))
        assertEquals(hosts.toSet(), ask.delta.hosts)
        rig.registry.grantConsent("weather", FakeToken(ask.request))
        assertEquals(hosts.toSet(), rig.registry.allowedHosts())
    }

    @Test
    fun `a caller that casts and changes the granted sets of a status changes nothing the registry allows`() {
        val rig = QaRig()
        val hosts = listOf("api.example.com", "geo.example.com")
        val manifest =
            withHosts("weather", *hosts.toTypedArray()).copy(
                permissions = listOf(COARSE, FINE),
                permissionReasonKeys = mapOf(COARSE to "r", FINE to "r"),
            )
        rig.add(manifest)
        rig.enableWithConsent("weather")
        val granted = Grant(setOf(COARSE, FINE), hosts.toSet())
        val status = rig.registry.status("weather")
        assertEquals(granted, status?.granted)
        runCatching { (status?.granted?.hosts as MutableSet<String>).add("evil.example.org") }
        val first = rig.registry.statuses[0]
        runCatching { (first.granted.permissions as MutableSet<String>).add("android.permission.X") }
        assertEquals(hosts.toSet(), rig.registry.allowedHosts())
        assertEquals(granted, rig.registry.status("weather")?.granted)
    }

    @Test
    fun `the same host in two modules stays allowed until the last of them is off`() {
        val rig = QaRig()
        listOf("weather", "news").forEach { rig.add(withHosts(it, "api.example.com")) }
        listOf("weather", "news").forEach { rig.enableWithConsent(it) }
        rig.registry.disable("weather")
        assertEquals(setOf("api.example.com"), rig.registry.allowedHosts())
        rig.registry.disable("news")
        assertEquals(emptySet<String>(), rig.registry.allowedHosts())
    }

    @Test
    fun `cards - a module with a pending consent or switched off is skipped as off`() {
        val rig = QaRig()
        rig.add(withHosts("todo", "api.example.com"))
        rig.add(plain("clock"))
        rig.registry.enable("todo")
        val lines = mutableListOf<String>()
        val shown = rig.registry.cardsToShow(listOf("todo", "clock"), { true }) { id, why -> lines += "$id:$why" }
        assertEquals(emptyList<String>(), shown)
        assertEquals(listOf("todo:off", "clock:off"), lines)
    }

    @Test
    @Disabled("known gap N1: after the revocation stop a stopped module is still listed as a card to show")
    fun `cards - after the revocation stop no card is shown`() {
        val rig = QaRig()
        rig.add(plain("clock"))
        rig.registry.enable("clock")
        rig.registry.onConnected()
        rig.registry.stopAllRevoked()
        val shown = rig.registry.cardsToShow(listOf("clock"), { true }) { _, _ -> }
        assertEquals(emptyList<String>(), shown)
    }

    private companion object {
        const val PERMISSION = "android.permission.ACCESS_COARSE_LOCATION"
        const val COARSE = PERMISSION
        const val FINE = "android.permission.ACCESS_FINE_LOCATION"
    }
}
