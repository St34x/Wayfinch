// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.glasses.page.Layouts.home
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** T1.417: the value type of the picture, its text-wall form, `PageImage.isLit`, and the privacy rules. */
class GlassesPictureTest {
    private val canary = "CANARY-7f3a-agent-text"

    @Test
    fun `T1_417-AC-4 toString of a picture holding a canary text prints box counts only`() {
        val tile = PageImage(2, 2, BooleanArray(4) { true })
        val picture = GlassesPicture(home, mapOf("card" to canary, "pop" to "x"), mapOf("hh" to tile))
        val text = picture.toString()
        assertFalse(text.contains(canary), text)
        assertFalse(text.contains("card"), "no box id either: $text")
        assertEquals("GlassesPicture(texts=3, images=4)", text)
        assertFalse(GlassesPicture.textWall(canary).toString().contains(canary))
    }

    @Test
    fun `the text wall is one text box on the whole 576 x 288 canvas, the driver's text-wall geometry`() {
        val wall = GlassesPicture.textWall("hello")
        val box = wall.layout.texts.single()
        assertEquals(PageRect(0, 0, 576, 288), box.rect)
        assertEquals(0, box.borderWidth)
        assertEquals(emptyList<ImageBox>(), wall.layout.images)
        assertEquals(mapOf(box.id to "hello"), wall.texts)
        assertEquals(emptyMap<String, PageImage>(), wall.images)
    }

    @Test
    fun `the empty picture has no box and no content`() {
        val empty = GlassesPicture.empty()
        assertEquals(PageLayout(emptyList()), empty.layout)
        assertTrue(empty.texts.isEmpty() && empty.images.isEmpty())
    }

    @Test
    fun `isLit reads the pixel at x, y with row 0 first, and is false outside the picture`() {
        val lit = BooleanArray(6) // 3 wide, 2 high
        lit[1] = true // x=1, y=0
        lit[5] = true // x=2, y=1
        val image = PageImage(3, 2, lit)
        val seen = (0 until 2).flatMap { y -> (0 until 3).map { x -> x to y }.filter { (x, y) -> image.isLit(x, y) } }
        assertEquals(listOf(1 to 0, 2 to 1), seen)
        for ((x, y) in listOf(-1 to 0, 0 to -1, 3 to 0, 0 to 2, Int.MIN_VALUE to 0, 0 to Int.MAX_VALUE)) {
            assertFalse(image.isLit(x, y), "$x,$y")
        }
    }

    @Test
    fun `isLit is false for a malformed picture instead of throwing`() {
        val image = PageImage(3, 3, BooleanArray(2) { true })
        assertFalse(image.isLit(2, 2))
        assertFalse(image.isLit(0, 0))
    }

    @Test
    fun `T1_417-AC-4 the new file calls no logger, ring or export`() {
        val root =
            generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
                .first { File(it, "settings.gradle.kts").isFile }
        val file = File(root, "glasses/src/main/kotlin/app/hudcompanion/glasses/page/GlassesPicture.kt")
        assertTrue(file.isFile, file.path)
        val code = violationsIn(file.readText())
        assertEquals(emptyList<String>(), code)
        assertTrue(violationsIn("fun f() { println(x) }").isNotEmpty(), "planted println not seen")
        assertTrue(violationsIn("fun f() { android.util.Log.d(\"t\", x) }").isNotEmpty(), "planted import not seen")
        assertTrue(violationsIn("val l = GlassesLog { }").isNotEmpty(), "planted log port not seen")
        assertTrue(violationsIn("fun f() { logger.info(x) }").isNotEmpty(), "planted logger not seen")
    }

    private fun violationsIn(source: String): List<String> {
        val code = source.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")
        val banned =
            listOf(
                "println",
                "Log.",
                "GlassesLog",
                "log.line",
                "logger",
                "Logger",
                "LogBundle",
                "export",
                "Ring",
                "Timber",
            )
        return banned.filter { code.contains(it) }
    }
}
