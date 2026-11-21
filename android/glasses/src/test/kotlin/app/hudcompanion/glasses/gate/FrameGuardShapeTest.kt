// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * The guard has one fixed policy: no constructor parameter, no instance state, no mutable table, and no second
 * allow table anywhere in the module's main code. A flag that switches a row on (an `allowImages` parameter, a
 * settings key read into a field, a second map) fails here.
 */
class FrameGuardShapeTest {
    private val tableType = Regex("""Map<\s*Int\s*,\s*(?:Mutable)?Set<\s*Int\s*>\s*>""")

    @Test
    fun `the guard is built without arguments and holds no instance state`() {
        val cls = FrameGuard::class.java
        assertTrue(cls.declaredConstructors.isNotEmpty())
        for (constructor in cls.declaredConstructors) {
            assertEquals(0, constructor.parameterCount, "constructor $constructor takes a parameter")
        }
        val instanceFields = cls.declaredFields.filterNot { it.isSynthetic || Modifier.isStatic(it.modifiers) }
        assertEquals(emptyList<String>(), instanceFields.map { it.name })
    }

    @Test
    fun `the tables are the fixed static fields of the companion and none of them can be reassigned`() {
        val fields = FrameGuard::class.java.declaredFields.filter { !it.isSynthetic && Modifier.isStatic(it.modifiers) }
        val expected =
            setOf(
                "Companion",
                "MAX_SERVICE",
                "NO_COMMAND",
                "ALLOWED",
                "DENIED_COMMANDS",
                "DENIED_SERVICES",
                "CLASSIFIED_SERVICES",
            )
        assertEquals(expected, fields.map { it.name }.toSet())
        for (field in fields) assertTrue(Modifier.isFinal(field.modifiers), "${field.name} is not final")
        val companionState =
            FrameGuard.Companion::class.java.declaredFields
                .filterNot { it.isSynthetic }
                .map { it.name }
        assertEquals(emptyList<String>(), companionState, "the companion object holds its own fields")
    }

    @Test
    fun `the module's main code declares exactly the two tables of the guard and no other`() {
        val sources =
            File("src/main/kotlin")
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .toList()
        assertTrue(sources.size > 5, "the scan saw only ${sources.map { it.name }}")
        val tables = sources.flatMap { file -> tableType.findAll(file.readText()).map { file.name }.toList() }
        assertEquals(listOf("FrameGuard.kt", "FrameGuard.kt"), tables)
    }

    @Test
    fun `the table detector finds a second table, mutable or not`() {
        val text = "val A: Map<Int, Set<Int>> = x\nval B: Map<Int,MutableSet<Int>> = y\nval C: Map<Int, String> = z"
        assertEquals(2, tableType.findAll(text).count())
    }
}
