// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * The 24-bit BMP the page hands the driver for a tile, decoded by the PLATFORM decoder (`BitmapFactory`) on the
 * emulator: odd sizes decode to the same width, height and pixels (lit white, unlit black, row 0 on top), and so does
 * the declared blank tile. The test sits in `:glasses` itself, so the module-internal `toBmpBase64` and
 * `BLANK_TILE_BASE64` are called directly: a lookup by name would break on the name Kotlin gives an `internal` member.
 */
class PageBmpDecodeInstrumentedTest {
    private fun decode(base64: String): Bitmap {
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertNotNull("the platform decoder returned null", bitmap)
        return checkNotNull(bitmap)
    }

    private fun differingPixels(
        bitmap: Bitmap,
        lit: BooleanArray,
    ): Int =
        (0 until lit.size).count { i ->
            val expected = if (lit[i]) WHITE else BLACK
            bitmap.getPixel(i % bitmap.width, i / bitmap.width) != expected
        }

    @Test
    fun oddSizedTilesDecodeToTheSamePixels() {
        for ((w, h) in SIZES) {
            val lit = BooleanArray(w * h) { (it / w * 3 + it % w) % 4 < 2 }
            val bitmap = decode(PageImage(w, h, lit).toBmpBase64())
            assertEquals("size of ${w}x$h", w to h, bitmap.width to bitmap.height)
            assertEquals("pixels of ${w}x$h that differ", 0, differingPixels(bitmap, lit))
        }
    }

    @Test
    fun theDeclaredBlankTileDecodesToOneBlackPixel() {
        val bitmap = decode(BLANK_TILE_BASE64)
        assertEquals(1 to 1, bitmap.width to bitmap.height)
        assertEquals(BLACK, bitmap.getPixel(0, 0))
    }

    private companion object {
        const val WHITE = -1
        const val BLACK = -0x1000000
        val SIZES =
            listOf(
                1 to 1,
                3 to 5,
                7 to 2,
                9 to 9,
                61 to 13,
                99 to 33,
                100 to 44,
                160 to 24,
                199 to 99,
                200 to 100,
            )
    }
}
