// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.shell.kit.MirrorZone
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The Home glasses mirror has no frame (operator 2026-11-14: "where the screen is mirrored, remove the frame";
 * 2026-11-15 again): the mirrored screen lies flat on the mirror zone. Two checks: the source of every file that
 * draws the mirror (code only, comments stripped) names no outline, stroke, fill, radius, shadow or frame drawable,
 * and the picture buffer of an empty page is the unlit colour in every pixel, rim included. Each check has a planted
 * negative: the old framed card (a foreground stroke) and a buffer with a painted rim must be caught.
 */
class MirrorNoFrameTest {
    private val home = "app/src/main/kotlin/app/hudcompanion/ui/home"
    private val kit = "shell/src/main/kotlin/app/hudcompanion/shell/kit"

    private fun code(path: String): String = stripComments(File(androidRoot, path).readText())

    private fun mirrorSources(): Map<String, String> {
        val placeholder = code("$kit/StatusCard.kt").let { it.substring(it.indexOf("public class GlassesPreview(")) }
        return mapOf(
            "MirrorCard" to code("$home/MirrorCard.kt"),
            "GlassesPictureView" to code("$home/GlassesPictureView.kt"),
            "GlassesPreview" to placeholder,
        )
    }

    @Test
    fun `no file that draws the mirror names a frame`() {
        mirrorSources().forEach { (name, source) ->
            assertEquals(emptyList<String>(), frameWords(source), "$name draws a frame")
        }
    }

    @Test
    fun `the zone keeps two colours and no edge colour - one source of truth for the mirror colours`() {
        val zone = code("$kit/MirrorZone.kt")
        val functions = Regex("""public fun (\w+)\(""").findAll(zone).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("fill", "offInk"), functions)
        assertEquals(emptyList<String>(), frameWords(zone), "MirrorZone names a frame colour")
    }

    @Test
    fun `an empty page fills every pixel with the unlit colour - no rim`() {
        listOf(true, false).forEach { night ->
            val ink = PreviewInk.of(PreviewColours.of(night), 1f, true)
            val pixels = PreviewFrame().fill(GlassesPicture.empty(), WIDTH, HEIGHT, ink)
            assertEquals(WIDTH * HEIGHT, pixels.size)
            val zone = MirrorZone.fill(night) and RGB
            assertEquals(zone, ink.unlit and RGB, "night=$night: the glasses' black is the zone")
            assertEquals(0, offUnlit(pixels, ink.unlit), "night=$night: a pixel differs from the zone")
        }
    }

    @Test
    fun `planted - the old card with a foreground outline is caught`() {
        val old =
            """
            init {
                foreground =
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        setStroke(style.px(Stroke.Phone.HAIRLINE_DP), MirrorZone.edge(style.night))
                    }
            }
            """.trimIndent()
        val expected = listOf("foreground", "setStroke", "GradientDrawable", "MirrorZone.edge", "Stroke.")
        assertEquals(expected.sorted(), frameWords(old).sorted())
        assertEquals(listOf("background", "cornerRadius"), frameWords("background = x; cornerRadius = 4f"))
    }

    @Test
    fun `planted - a painted rim in the picture buffer is caught, a comment about a frame is not code`() {
        val ink = PreviewInk.of(PreviewColours.of(night = true), 1f, true)
        val pixels = PreviewFrame().fill(GlassesPicture.empty(), WIDTH, HEIGHT, ink).copyOf()
        (0 until WIDTH).forEach { x -> pixels[x] = ink.lit }
        assertEquals(WIDTH, offUnlit(pixels, ink.unlit), "the top rim row is seen")
        val comment = stripComments("/** no outline, no stroke */ val a = 1 // setStroke")
        assertTrue(frameWords(comment).isEmpty(), "comments are not code: $comment")
    }

    private fun offUnlit(
        pixels: IntArray,
        unlit: Int,
    ): Int = pixels.count { it != unlit }

    private fun stripComments(source: String): String =
        source.replace(Regex("""/\*[\s\S]*?\*/"""), "").replace(Regex("""//[^\n]*"""), "")

    private fun frameWords(source: String): List<String> = FRAME_WORDS.filter { it in source }

    private companion object {
        const val WIDTH = 288
        const val HEIGHT = 144
        const val RGB = 0xFFFFFF

        val FRAME_WORDS =
            listOf(
                "foreground",
                "background",
                "setStroke",
                "GradientDrawable",
                "ShapeDrawable",
                "MirrorZone.edge",
                "Stroke.",
                "cornerRadius",
                "setColor",
                "elevation",
                "clipToOutline",
                "outlineProvider",
                "drawRoundRect",
                "drawRect",
            )
    }
}
