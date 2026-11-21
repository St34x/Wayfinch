// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageLayout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier

/**
 * SAT-DT-21a-01 from the task text, with a different oracle than the planted-name check: a white list. Every public
 * method of the port and of its two implementations takes only the page types (a layout, a text, a picture for a
 * declared id) or, on the fake, a scripted event. A new parameter type (bytes, base64 text as a second string,
 * coordinates, a driver handle) fails here and has to be argued.
 */
class GlassesPortParameterWhitelistTest {
    private val allowed =
        setOf(
            String::class.java,
            PageLayout::class.java,
            PageImage::class.java,
            GlassesEvent::class.java,
            GlassesSettings::class.java, // T1.462: the reported settings, typed values
        )

    /** T1.462: the settings calls take a level, a switch or the height and distance, nothing else. */
    private val settingsCalls =
        mapOf(
            "setBrightness" to listOf(Int::class.java),
            "setAutoBrightness" to listOf(Boolean::class.java),
            "setSilent" to listOf(Boolean::class.java),
            "setPosition" to listOf(Int::class.java, Int::class.java),
            "setHeadUp" to listOf(Boolean::class.java),
            "setHeadUpAngle" to listOf(Int::class.java),
        )

    private fun publicMethods(type: Class<*>) =
        type.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }

    private fun badParameters(type: Class<*>): List<String> =
        publicMethods(type)
            .filter { method -> method.parameterTypes.any { it !in allowed } }
            .filterNot { method -> settingsCalls[method.name] == method.parameterTypes.toList() }
            .map { method -> "${type.simpleName}.${method.name}${method.parameterTypes.map { it.simpleName }}" }

    @Test
    fun `the port and both implementations take only layouts, texts, pictures by id and scripted events`() {
        assertEquals(emptyList<String>(), badParameters(GlassesPort::class.java))
        assertEquals(emptyList<String>(), badParameters(G2GlassesPort::class.java))
        assertEquals(emptyList<String>(), badParameters(FakeGlasses::class.java))
    }

    @Test
    fun `a text and a picture each go with one declared id and nothing else`() {
        val setText = GlassesPort::class.java.methods.single { it.name == "setText" }
        val setImage = GlassesPort::class.java.methods.single { it.name == "setImage" }
        assertEquals(listOf(String::class.java, String::class.java), setText.parameterTypes.toList())
        assertEquals(listOf(String::class.java, PageImage::class.java), setImage.parameterTypes.toList())
    }

    @Test
    fun `the whitelist check flags a method that takes bytes, a long, or a second string beside a picture`() {
        // control: the oracle must be able to fail
        val planted = PlantedSurface::class.java
        assertEquals(
            listOf("PlantedSurface.sendAt[PageImage, int]", "PlantedSurface.sendBytes[byte[]]"),
            badParameters(planted).sorted(),
        )
    }

    @Suppress("unused") // planted shape for the control above
    interface PlantedSurface {
        fun sendBytes(data: ByteArray)

        fun sendAt(
            image: PageImage,
            x: Int,
        )

        fun fine(
            id: String,
            image: PageImage,
        )
    }
}
