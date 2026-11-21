// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.revoke

import app.hudcompanion.core.revoke.RevokedFlag
import app.hudcompanion.core.revoke.RevokedFlagStorage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * SEC SF-12 (SAT-PL-74 at the module edge): outside this module the only way to clear the revoked or the
 * wipe-pending flag is `RevokeWiring.clearAfterNewEnrolment`. `explicitApi()` makes every public declaration say
 * `public`, so the scan of `link/revoke` is the module's public surface there; Kotlin `internal` classes are public in
 * the bytecode, the property getter is mangled and `@JvmSynthetic`.
 */
class RevokeApiTest {
    private val sources =
        File("src/main/kotlin/app/hudcompanion/hermeslink/link/revoke").walk().filter { it.extension == "kt" }.toList()

    @Test
    fun `the public surface of link revoke is RevokeWiring with no flag, storage or pending member`() {
        assertTrue(sources.size >= MIN_SOURCES, "scan found ${sources.size} files")
        val public =
            sources.flatMap { f -> f.readLines().mapNotNull { DECLARATION.find(it)?.groupValues?.get(1) } }.sorted()
        assertEquals(ALLOWED.sorted(), public)
    }

    @Test
    fun `no public non-synthetic RevokeWiring member hands out the flag or its storage, mangled names included`() {
        val type = RevokeWiring::class.java
        val handsOut = { m: Method -> FLAG_TYPES.any { it.isAssignableFrom(m.returnType) } }
        assertTrue(type.declaredMethods.any(handsOut), "positive control: the internal flag getter")
        val open = type.methods.filter { handsOut(it) && Modifier.isPublic(it.modifiers) && !it.isSynthetic }
        assertEquals(emptyList<String>(), open.map { it.toString() })
    }

    private companion object {
        const val MIN_SOURCES = 2
        val DECLARATION = Regex("""^\s*public\s+(?:\w+\s+)*(?:class|interface|object|val|var|fun)\s+(\w+)""")
        val ALLOWED =
            listOf("RevokeWiring", "sequence", "resumeAtStart", "armCanary", "clearAfterNewEnrolment", "remember")
        val FLAG_TYPES = listOf(RevokedFlag::class.java, RevokedFlagStorage::class.java)
    }
}
