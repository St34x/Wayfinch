// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import app.hudcompanion.moduleapi.glance.GlancePort
import app.hudcompanion.moduleapi.glance.GlanceRefusedException
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.moduleapi.glance.GlyphId
import app.hudcompanion.moduleapi.glance.declaresGlance
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What the module contract says about publishing: only a declared kind, through one interface method. */
class GlancePortTest {
    private val manifest = withGlances(glance("weather.temperature"), glance("weather.wind"))

    /** A hub in the shape T1.303a will have: it asks [declaresGlance] before it takes a value. */
    private class CheckingPort(
        private val manifest: ModuleManifest,
    ) : GlancePort {
        val taken = mutableMapOf<String, GlanceValue?>()

        override fun publish(
            kind: String,
            value: GlanceValue?,
        ) {
            if (!declaresGlance(manifest, kind)) throw GlanceRefusedException(kind)
            taken[kind] = value
        }
    }

    @Test
    fun `a declared kind is declared and every other kind is not`() {
        assertTrue(declaresGlance(manifest, "weather.temperature"))
        assertTrue(declaresGlance(manifest, "weather.wind"))
        val absent = listOf("weather", "weather.", "Weather.wind", "weather.wind ", "todo.open", "battery.glasses", "")
        for (kind in absent) {
            assertFalse(declaresGlance(manifest, kind), kind)
        }
    }

    @Test
    fun `a manifest without glances declares no kind`() {
        assertFalse(declaresGlance(VALID, "weather.temperature"))
    }

    @Test
    fun `an undeclared kind is refused with its name, a declared one takes the value or none`() {
        val port = CheckingPort(manifest)
        val cloud = GlanceValue(GlyphId.CLOUD, "27c")
        port.publish("weather.temperature", cloud)
        port.publish("weather.wind", null)
        assertEquals(mapOf("weather.temperature" to cloud, "weather.wind" to null), port.taken)
        val refused = assertThrows(GlanceRefusedException::class.java) { port.publish("todo.open", null) }
        assertEquals("todo.open", refused.kind)
        assertEquals("glance refused: todo.open", refused.message)
        assertInstanceOf(RuntimeException::class.java, refused)
        assertEquals(setOf("weather.temperature", "weather.wind"), port.taken.keys)
    }

    @Test
    fun `the port has one method and the context hands it out as glances`() {
        val methods = GlancePort::class.java.methods
        assertEquals(setOf("publish"), methods.map { it.name }.toSet())
        assertEquals(GlancePort::class.java, ModuleContext::class.java.getMethod("getGlances").returnType)
    }
}
