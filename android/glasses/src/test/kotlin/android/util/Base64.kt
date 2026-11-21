// SPDX-License-Identifier: Apache-2.0
package android.util

/**
 * Test-only stand-in for the platform class (see `android.graphics.Bitmap` in the test sources): the unit-test
 * android.jar returns null from `decode`, so the vendored driver drops every image. Only `decode` with `DEFAULT`, the
 * one call the driver's image path makes; the MIME decoder skips line breaks as the platform's `DEFAULT` does.
 */
object Base64 {
    const val DEFAULT = 0

    @JvmStatic
    fun decode(
        str: String,
        flags: Int,
    ): ByteArray {
        require(flags == DEFAULT) { "only DEFAULT is modelled" }
        return java.util.Base64
            .getMimeDecoder()
            .decode(str)
    }
}
