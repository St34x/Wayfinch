// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** QA delta tests for the T1.155c fix round (status part): a caller that casts or keeps what the registry gave it. */
class RegistryDeltaStatusTest {
    @Test
    fun `status copies both granted sets, also after a later grant, a disable and a new grant`() {
        val rig = DeltaRig()
        val hosts = setOf("a.example.com", "b.example.com")
        val permissions = setOf(DELTA_COARSE, "android.permission.ACCESS_FINE_LOCATION")
        rig.add(
            withHosts("weather", "a.example.com", "b.example.com").copy(
                permissions = permissions.toList(),
                permissionReasonKeys = permissions.associateWith { "r" },
            ),
        )
        val beforeAnyGrant = checkNotNull(rig.registry.status("weather"))
        rig.enableWithConsent("weather")
        val first = checkNotNull(rig.registry.status("weather"))
        assertEquals(Grant(permissions, hosts), first.granted)
        // A caller that casts and changes the copy it got: the attack must really land on the copy.
        assertTrue(tryAdd(first.granted.hosts, "evil.example.org"), "the copy of the hosts is not changeable")
        assertTrue(tryAdd(first.granted.permissions, "android.permission.CAMERA"), "the permission copy is fixed")
        assertEquals(Grant(permissions, hosts), rig.registry.status("weather")?.granted)
        val listed = rig.registry.statuses
        assertEquals(Grant(permissions, hosts), listed.single().granted)
        // A later change of the registry's own grant reaches neither older copy.
        rig.registry.disable("weather")
        assertEquals(Grant.NONE, rig.registry.status("weather")?.granted)
        assertEquals(hosts + "evil.example.org", first.granted.hosts)
        rig.enableWithConsent("weather")
        val third = checkNotNull(rig.registry.status("weather"))
        assertEquals(Grant(permissions, hosts), third.granted)
        assertEquals(Grant.NONE, beforeAnyGrant.granted)
        // The copy made while nothing is granted may be fixed or open, the shared empty grant stays empty.
        rig.registry.disable("weather")
        val off = checkNotNull(rig.registry.status("weather"))
        tryAdd(off.granted.hosts, "x.example.org")
        tryAdd(off.granted.permissions, "android.permission.CAMERA")
        assertEquals(Grant.NONE, rig.registry.status("weather")?.granted)
        assertTrue(Grant.NONE.hosts.isEmpty() && Grant.NONE.permissions.isEmpty())
    }

    @Test
    fun `a set the caller passed to restore and changed afterwards does not change the grant`() {
        val rig = DeltaRig()
        rig.add(withPermissionAndHosts("weather", "a.example.com"))
        val hosts = mutableSetOf("a.example.com")
        val permissions = mutableSetOf("android.permission.ACCESS_COARSE_LOCATION")
        val result = rig.registry.restore("weather", Grant(permissions, hosts))
        assertEquals(Change.Applied(ModuleState.ENABLED), result)
        hosts += "evil.example.org"
        permissions += "android.permission.CAMERA"
        val granted = rig.registry.status("weather")?.granted
        assertEquals(setOf("a.example.com"), granted?.hosts)
        assertEquals(setOf("android.permission.ACCESS_COARSE_LOCATION"), granted?.permissions)
    }

    /** The attack of a caller that casts a read-only set: true when the set took the new value. */
    @Suppress("UNCHECKED_CAST") // the attack is exactly this cast
    private fun tryAdd(
        set: Set<String>,
        value: String,
    ): Boolean = runCatching { (set as MutableSet<String>).add(value) }.getOrDefault(false)
}

private const val DELTA_COARSE = "android.permission.ACCESS_COARSE_LOCATION"
