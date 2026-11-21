// SPDX-License-Identifier: Apache-2.0
package android.graphics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Test-only stand-in for the platform class (see [Bitmap]): decodes the size of a BMP (the `BM` signature, width and
 * height little-endian at bytes 18 and 22) and returns null for anything else, as the platform does for data it
 * cannot decode. The pixels are not read; the stand-in [Bitmap] is all black.
 */
object BitmapFactory {
    private const val WIDTH_AT = 18
    private const val HEIGHT_AT = 22
    private const val HEADER_BYTES = 26

    @JvmStatic
    fun decodeByteArray(
        data: ByteArray,
        offset: Int,
        length: Int,
    ): Bitmap? {
        val bytes = data.copyOfRange(offset, offset + length)
        if (bytes.size < HEADER_BYTES || bytes[0] != 'B'.code.toByte() || bytes[1] != 'M'.code.toByte()) return null
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val width = header.getInt(WIDTH_AT)
        val height = abs(header.getInt(HEIGHT_AT))
        return if (width > 0 && height > 0) Bitmap(width, height) else null
    }
}
