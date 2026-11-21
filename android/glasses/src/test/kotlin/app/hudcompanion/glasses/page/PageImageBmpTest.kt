// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.random.Random

/**
 * The 1-bit picture to 24-bit BMP path ([PageImage.toBmpBase64]) on odd sizes, read back by an independent parser
 * (BMP layout: 14-byte file header, 40-byte info header, bottom-up rows padded to 4 bytes) and by the JDK's own
 * BMP reader. The Android platform decoder is not reachable from the JVM; it has its own instrumented check.
 */
class PageImageBmpTest {
    private class Parsed(
        val width: Int,
        val height: Int,
        val pixels: Array<IntArray>,
        val padding: List<Byte>,
    )

    private fun parse(base64: String): Parsed {
        val bytes = Base64.getDecoder().decode(base64)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals('B'.code.toByte(), bytes[0])
        assertEquals('M'.code.toByte(), bytes[1])
        val declaredSize = b.getInt(2)
        val dataOffset = b.getInt(10)
        val headerSize = b.getInt(14)
        val width = b.getInt(18)
        val height = b.getInt(22)
        val planes = b.getShort(26).toInt()
        val bits = b.getShort(28).toInt()
        val compression = b.getInt(30)
        assertEquals(bytes.size, declaredSize, "file size field")
        assertEquals(54, dataOffset)
        assertEquals(40, headerSize)
        assertEquals(1, planes)
        assertEquals(24, bits, "bits per pixel")
        assertEquals(0, compression, "BI_RGB")
        val stride = (width * 3 + 3) / 4 * 4
        assertEquals(54 + stride * height, bytes.size, "pixel data length for ${width}x$height")
        assertEquals(stride * height, b.getInt(34), "image size field")
        val padding = mutableListOf<Byte>()
        val pixels =
            Array(height) { row ->
                val start = 54 + (height - 1 - row) * stride
                for (i in width * 3 until stride) padding += bytes[start + i]
                IntArray(width) { x ->
                    val r = bytes[start + x * 3].toInt() and 0xFF
                    val g = bytes[start + x * 3 + 1].toInt() and 0xFF
                    val bl = bytes[start + x * 3 + 2].toInt() and 0xFF
                    assertTrue(r == g && g == bl, "grey pixel")
                    r
                }
            }
        return Parsed(width, height, pixels, padding)
    }

    private fun check(
        width: Int,
        height: Int,
        lit: (Int, Int) -> Boolean,
    ) {
        val image = PageImage(width, height, BooleanArray(width * height) { lit(it % width, it / width) })
        assertTrue(image.wellFormed)
        val parsed = parse(image.toBmpBase64())
        assertEquals(width to height, parsed.width to parsed.height)
        assertEquals(emptyList<Byte>(), parsed.padding.filter { it != 0.toByte() }, "row padding is zero")
        for (y in 0 until height) {
            for (x in 0 until width) {
                assertEquals(if (lit(x, y)) 255 else 0, parsed.pixels[y][x], "pixel $x,$y of ${width}x$height")
            }
        }
    }

    @Test
    fun `every size from 1x1 to 9x9 round-trips with lit white and unlit black, row 0 on top`() {
        for (w in 1..9) for (h in 1..9) check(w, h) { x, y -> (x * 7 + y * 3 + w) % 2 == 0 }
    }

    @Test
    fun `the v1 tile sizes and the largest tile round-trip`() {
        for ((w, h) in listOf(200 to 100, 200 to 60, 160 to 24, 100 to 44, 199 to 99, 197 to 1, 1 to 100)) {
            check(w, h) { x, y -> (x + y) % 3 == 0 }
        }
    }

    @Test
    fun `an all unlit and an all lit picture are uniform black and white`() {
        check(13, 5) { _, _ -> false }
        check(13, 5) { _, _ -> true }
    }

    @Test
    fun `random sizes up to 200x100 round-trip`() {
        val random = Random(90)
        repeat(300) {
            val w = random.nextInt(1, 201)
            val h = random.nextInt(1, 101)
            val salt = random.nextInt()
            check(w, h) { x, y -> ((x * 31 + y * 17) xor salt) and 4 != 0 }
        }
    }

    @Test
    fun `the JDK BMP reader decodes the picture to the same pixels`() {
        for ((w, h) in listOf(1 to 1, 3 to 5, 7 to 2, 200 to 100, 61 to 13)) {
            val lit = BooleanArray(w * h) { (it / w + it % w) % 4 < 2 }
            val bytes = Base64.getDecoder().decode(PageImage(w, h, lit).toBmpBase64())
            val decoded = checkNotNull(ImageIO.read(ByteArrayInputStream(bytes))) { "no reader for ${w}x$h" }
            assertEquals(w to h, decoded.width to decoded.height)
            val rgb = (0 until w * h).map { decoded.getRGB(it % w, it / w) and 0xFFFFFF }
            assertEquals(lit.map { if (it) 0xFFFFFF else 0 }, rgb, "pixels of ${w}x$h")
        }
    }

    @Test
    fun `wellFormed is false for a pixel array of the wrong length or a non-positive size`() {
        assertFalse(PageImage(0, 0, BooleanArray(0)).wellFormed)
        assertFalse(PageImage(-3, -4, BooleanArray(12)).wellFormed)
        assertFalse(PageImage(0, 5, BooleanArray(0)).wellFormed)
        assertFalse(PageImage(5, 0, BooleanArray(0)).wellFormed)
        assertFalse(PageImage(3, 3, BooleanArray(8)).wellFormed)
        assertFalse(PageImage(3, 3, BooleanArray(10)).wellFormed)
        assertTrue(PageImage(3, 3, BooleanArray(9)).wellFormed)
    }

    @Test
    fun `a size whose product overflows Int is not well formed`() {
        assertFalse(PageImage(65_536, 65_536, BooleanArray(0)).wellFormed)
        assertFalse(PageImage(Int.MAX_VALUE, 2, BooleanArray(1)).wellFormed)
        assertFalse(PageImage(46_341, 46_341, BooleanArray(1)).wellFormed)
    }
}
