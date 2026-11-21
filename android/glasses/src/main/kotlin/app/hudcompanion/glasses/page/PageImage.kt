// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * A 1-bit picture for one image box: [lit] holds `width * height` pixels, row 0 first, `true` = lit.
 * [G2Page.setImage] takes exactly the declared box size; the driver then draws it 1:1 (its aspect-fit scale is 1)
 * and quantises it to the glasses' pixel format.
 */
public class PageImage(
    public val width: Int,
    public val height: Int,
    private val lit: BooleanArray,
) {
    /** True when the size is positive and [lit] holds exactly one entry per pixel. */
    internal val wellFormed: Boolean get() = width > 0 && height > 0 && lit.size.toLong() == width.toLong() * height

    /** True when pixel ([x], [y]) is lit; false outside the picture and for a malformed picture. */
    public fun isLit(
        x: Int,
        y: Int,
    ): Boolean = inside(x, y) && lit[y * width + x]

    private fun inside(
        x: Int,
        y: Int,
    ): Boolean = wellFormed && x in 0 until width && y in 0 until height

    /** A copy the caller's later writes to its own array cannot reach. */
    internal fun snapshot(): PageImage = PageImage(width, height, lit.copyOf())

    /**
     * The picture as a base64 24-bit BMP, lit pixels white and unlit black (black is unlit on the lens): the format of
     * the declared blank tile, which the driver is known to decode. A 1-bit BMP would be 24 times smaller; whether the
     * platform decoder takes it is `[not run]`. Call only when [wellFormed].
     */
    internal fun toBmpBase64(): String {
        val row = (width * BYTES_PER_PIXEL + ROW_ALIGN - 1) / ROW_ALIGN * ROW_ALIGN
        val size = HEADER_BYTES + row * height
        val out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        out
            .put('B'.code.toByte())
            .put('M'.code.toByte())
            .putInt(size)
            .putInt(0)
            .putInt(HEADER_BYTES)
        out
            .putInt(INFO_BYTES)
            .putInt(width)
            .putInt(height)
            .putShort(PLANES)
            .putShort(BITS_PER_PIXEL)
        out
            .putInt(0)
            .putInt(row * height)
            .putInt(PIXELS_PER_METER)
            .putInt(PIXELS_PER_METER)
            .putInt(0)
            .putInt(0)
        for (y in height - 1 downTo 0) {
            val start = out.position()
            for (x in 0 until width) {
                val shade = if (lit[y * width + x]) WHITE else BLACK
                out.put(shade).put(shade).put(shade)
            }
            out.position(start + row)
        }
        return Base64.getEncoder().encodeToString(out.array())
    }

    private companion object {
        const val BYTES_PER_PIXEL = 3
        const val ROW_ALIGN = 4
        const val INFO_BYTES = 40
        const val HEADER_BYTES = 14 + INFO_BYTES
        const val PLANES: Short = 1
        const val BITS_PER_PIXEL: Short = 24
        const val PIXELS_PER_METER = 2835
        const val WHITE: Byte = -1
        const val BLACK: Byte = 0
    }
}
