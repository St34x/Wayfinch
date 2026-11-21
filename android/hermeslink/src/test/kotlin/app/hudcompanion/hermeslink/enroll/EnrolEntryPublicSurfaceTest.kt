// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * T1.23k0 "the smallest public surface": the compiled `EnrolEntry` offers exactly nine public methods (the guarded
 * start-up check, the read-only marker probe, "enrolled or not" (T1.23m), the stored revoked flag (T1.371), the
 * read-only other-server compare (T1.376a, B3), a fresh key, one run, cancel, and T1.264b's
 * register-only step-5 content hook) and its companion
 * exactly `get`. An `internal` member is compiled public with a `$module` suffix in its name; those are Kotlin-only and
 * not counted here.
 */
class EnrolEntryPublicSurfaceTest {
    @Test
    fun `the facade has exactly nine public methods and the companion exactly get`() {
        assertEquals(
            setOf(
                "startupCheck",
                "hasPendingMarker",
                "enrolled",
                "revoked",
                "otherServer",
                "newEnrolmentKey",
                "run",
                "cancel",
                "registerContentWipe",
            ),
            publicNames(EnrolEntry::class.java.declaredMethods),
        )
        assertEquals(setOf("get"), publicNames(EnrolEntry.Companion::class.java.declaredMethods))
    }

    @Test
    fun `no public method of the facade hands out a store, a marker, a gate, a wiring or a log`() {
        val leaked =
            EnrolEntry::class.java.declaredMethods
                .filter { Modifier.isPublic(it.modifiers) && '$' !in it.name }
                .map { it.returnType.simpleName }
                .filter { it in INTERNALS }
        assertEquals(emptyList<String>(), leaked)
    }

    private companion object {
        val INTERNALS =
            setOf(
                "EnrolMarker",
                "EnrolStartupGate",
                "EnrolAttempt",
                "EnrolStores",
                "RevokeWiring",
                "IdentityStores",
                "DeviceKeys",
                "LinkLog",
                "SharedPreferences",
            )

        fun publicNames(methods: Array<Method>): Set<String> =
            methods
                .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && '$' !in it.name }
                .map { it.name }
                .toSet()
    }
}
