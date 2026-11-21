// SPDX-License-Identifier: Apache-2.0
package android.graphics

/**
 * Test-only stand-in for the platform class, so the vendored driver can convert an image box's tile on the JVM: the
 * unit-test android.jar returns defaults (a null bitmap), and the driver then drops every image. Test classes come
 * before android.jar on the unit-test class path, so this class wins there; it is never in a shipped build. Only the
 * members the driver's tile conversion calls; every pixel reads black (0), the colour of the declared blank tile.
 */
class Bitmap(
    val width: Int,
    val height: Int,
) {
    fun getPixel(
        x: Int,
        y: Int,
    ): Int {
        require(x in 0 until width && y in 0 until height) { "pixel $x,$y outside $width x $height" }
        return 0
    }

    fun recycle() = Unit

    enum class Config { ARGB_8888 }

    companion object {
        @JvmStatic
        fun createBitmap(
            width: Int,
            height: Int,
            config: Config,
        ): Bitmap {
            require(config == Config.ARGB_8888) { "only ARGB_8888 is modelled" }
            return Bitmap(width, height)
        }
    }
}
