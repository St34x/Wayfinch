// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.glasses.page.PageImage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Method

/**
 * The surface of the glasses port: page operations by declared id, no way to hand it bytes, base64 or coordinates for
 * an image (the pixels come from the core's picture type only).
 */
class GlassesPortSurfaceTest {
    private val rawTypes =
        setOf(
            ByteArray::class.java,
            CharArray::class.java,
            ShortArray::class.java,
            IntArray::class.java,
            LongArray::class.java,
            FloatArray::class.java,
            BooleanArray::class.java,
            java.nio.ByteBuffer::class.java,
        )
    private val rawName = Regex("raw|base64|bytes|bitmap|pixel", RegexOption.IGNORE_CASE)
    private val number =
        setOf(Int::class.java, Long::class.java, Float::class.java, Double::class.java, Short::class.java)

    /** Public methods that could carry pixels around the picture type: arrays, raw-ish names, an image plus numbers. */
    private fun offenders(type: Class<*>): List<String> =
        type.declaredMethods
            .filter {
                !it.isSynthetic &&
                    java.lang.reflect.Modifier
                        .isPublic(it.modifiers)
            }.filter { carriesPixels(it) }
            .map { it.name }

    private fun carriesPixels(method: Method): Boolean {
        val params = method.parameterTypes.toList()
        val coordinates = PageImage::class.java in params && params.any { it in number }
        return params.any { it in rawTypes } || rawName.containsMatchIn(method.name) || coordinates
    }

    @Suppress("unused") // planted shape for the surface check
    private interface PlantedRaw {
        fun sendRaw(bytes: ByteArray)
    }

    @Suppress("unused") // planted shape for the surface check
    private interface PlantedBase64 {
        fun sendBase64(data: String)
    }

    @Suppress("unused") // planted shape for the surface check
    private interface PlantedCoordinates {
        fun draw(
            image: PageImage,
            x: Int,
            y: Int,
        )
    }

    @Test
    fun `the port offers declare, relayout, setText, setImage by id, release and its state, and nothing else`() {
        val methods =
            GlassesPort::class.java.methods
                .filterNot { it.isSynthetic } // the jvm-default bridge of releaseScreen
                .map { it.name }
                .toSet()
        assertEquals(
            setOf(
                "declare",
                "relayout",
                "setText",
                "setImage",
                "release",
                "releaseScreen", // T1.441 / T1.451: give the screen to the firmware dashboard
                "getEvents",
                "getMicStreaming",
                "getRebuildPending",
                "getPicture",
                // T1.462: the display settings, each one gate-checked 0x09:1 frame (numbers and switches only)
                "setBrightness",
                "setAutoBrightness",
                "setSilent",
                "setPosition",
                "getSettings",
                // HEADUP-DRV: the head-up switch alone and the driver's angle write (a switch, a number of degrees)
                "setHeadUp",
                "setHeadUpAngle",
                // NOTIF-COUNT: one settings read (0x09:2) alone, no value
                "refreshSettings",
            ),
            methods,
        )
        val setImage = GlassesPort::class.java.methods.single { it.name == "setImage" }
        assertEquals(listOf(String::class.java, PageImage::class.java), setImage.parameterTypes.toList())
    }

    @Test
    fun `no public method of the port or its two implementations takes pixels around the picture type`() {
        assertEquals(emptyList<String>(), offenders(GlassesPort::class.java))
        assertEquals(emptyList<String>(), offenders(G2GlassesPort::class.java))
        assertEquals(emptyList<String>(), offenders(FakeGlasses::class.java))
    }

    @Test
    fun `the surface check flags a raw bytes method, a base64 method and an image with coordinates`() {
        assertEquals(listOf("sendRaw"), offenders(PlantedRaw::class.java))
        assertEquals(listOf("sendBase64"), offenders(PlantedBase64::class.java))
        assertEquals(listOf("draw"), offenders(PlantedCoordinates::class.java))
    }
}
