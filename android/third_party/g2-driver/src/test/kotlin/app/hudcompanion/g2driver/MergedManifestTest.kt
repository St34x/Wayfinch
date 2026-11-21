// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The merged release manifest of the library declares at most the two Bluetooth permissions and never INTERNET. */
class MergedManifestTest {
    private val allowed = setOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT")

    /** Names of every `uses-permission` element (also `-sdk-23` and `-sdk-m`) in a manifest text. */
    private fun permissions(manifest: String): Set<String> =
        Regex("<uses-permission[\\w-]*\\s[^>]*?android:name=\"([^\"]+)\"")
            .findAll(manifest)
            .map { it.groupValues[1] }
            .toSet()

    @Test
    fun `the merged library manifest asks for nothing but the two Bluetooth permissions`() {
        val path = checkNotNull(System.getProperty("g2driver.mergedManifest")) { "g2driver.mergedManifest is not set" }
        val manifest = File(path).readText()
        assertTrue(manifest.contains("<manifest"), "not a manifest: $path")
        assertEquals(emptySet<String>(), permissions(manifest) - allowed)
    }

    @Test
    fun `a planted INTERNET or location permission is found`() {
        val planted =
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <uses-permission android:name="android.permission.BLUETOOTH_SCAN" />
                <uses-permission-sdk-23 android:name="android.permission.INTERNET" />
                <uses-permission android:maxSdkVersion="30" android:name="android.permission.ACCESS_FINE_LOCATION" />
            </manifest>
            """.trimIndent()
        assertEquals(
            setOf("android.permission.INTERNET", "android.permission.ACCESS_FINE_LOCATION"),
            permissions(planted) - allowed,
        )
    }
}
