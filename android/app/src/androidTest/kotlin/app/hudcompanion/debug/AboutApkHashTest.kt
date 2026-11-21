// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

private const val SHA256_HEX_LENGTH = 64
private const val LOW_BYTE = 0xff
private const val BUFFER = 8192

/**
 * T1.246 acceptance 5: the SHA-256 the About screen shows is the SHA-256 of the installed APK file. The expected value
 * is made twice without the app's own code: by `sha256sum` in the device shell (the file `pm path` names), and by a
 * digest of that file here. Both must equal the text on the screen and [installedApkSha256].
 */
class AboutApkHashTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    @Test
    fun aboutShowsTheSha256OfTheInstalledApk() {
        val apk = installedApkPath()
        val byShell = shell("sha256sum $apk").trim().substringBefore(' ')
        assertEquals("sha256sum prints 64 lower-case hex digits", SHA256_HEX_LENGTH, byShell.length)
        assertTrue("sha256sum output: '$byShell'", byShell.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals("shell sha256sum against a digest of the same file", byShell, digestOf(File(apk)))
        assertEquals("the value the screen is built from", byShell, installedApkSha256(target))
        assertEquals("the text on the About screen", byShell, shownApkSha256())
    }

    /** The path of the installed base APK, from the package manager's own shell command (`package:<path>` lines). */
    private fun installedApkPath(): String =
        shell("pm path ${target.packageName}")
            .lines()
            .map { it.trim().removePrefix("package:") }
            .first { it.endsWith("/base.apk") }

    private fun shell(command: String): String =
        FileInputStream(instrumentation.uiAutomation.executeShellCommand(command).fileDescriptor)
            .use { it.readBytes().toString(Charsets.UTF_8) }

    private fun digestOf(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and LOW_BYTE) }
    }

    /** Opens the About screen and returns the value under its "Installed APK SHA-256" label. */
    private fun shownApkSha256(): String {
        val intent = Intent(target, AboutActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            val label = target.getString(R.string.about_apk_sha256)
            val shown = mutableListOf<String>()
            instrumentation.runOnMainSync { shown += texts(activity.window.decorView) }
            val rows = shown.filter { it.startsWith("$label\n") }
            assertEquals("one row labelled '$label' among $shown", 1, rows.size)
            return rows.single().removePrefix("$label\n")
        } finally {
            finish(activity)
        }
    }

    private fun finish(activity: Activity) = instrumentation.runOnMainSync { activity.finish() }

    private fun texts(view: View): List<String> =
        when (view) {
            is TextView -> listOf(view.text.toString())
            is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
            else -> emptyList()
        }
}
