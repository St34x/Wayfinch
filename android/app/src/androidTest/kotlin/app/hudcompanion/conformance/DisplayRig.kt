// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conformance

import android.app.Instrumentation
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource

/** A window in dp and a font scale; the emulator is set to it by [DisplayRig]. */
data class Viewport(
    val widthDp: Int,
    val heightDp: Int,
    val fontScale: Float = 1f,
) {
    val label: String get() = "${widthDp}x$heightDp-font${(fontScale * PERCENT).toInt()}"

    companion object {
        /** The reference window of `10-phone-screens.md` and the small case. */
        val REFERENCE = Viewport(412, 915)
        val SMALL = Viewport(360, 640)
        val SMALL_200 = Viewport(360, 640, fontScale = 2f)
        val REFERENCE_200 = Viewport(412, 915, fontScale = 2f)
        val ALL = listOf(REFERENCE, SMALL, REFERENCE_200, SMALL_200)
        private const val PERCENT = 100
    }
}

/**
 * Sets the emulator's display to a [Viewport] through the shell (`wm size`, `wm density`, `settings put system
 * font_scale`) and puts it back after the test. The density is a fixed 320 dpi (scale 2), so the size in pixels is
 * twice the dp and the physical 1080 x 2400 screen holds both windows. Apply it BEFORE the screen opens: a running
 * activity is recreated by the configuration change and a test would hold the stale one. [apply] and [after] return
 * only when the font scale has held in the app process (see [settleFont]). Use as a JUnit rule.
 */
class DisplayRig : ExternalResource() {
    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private var fontBefore: String? = null

    /** Sets the viewport and waits until the platform reports it; throws when it never does. */
    fun apply(viewport: Viewport) {
        if (fontBefore == null) fontBefore = shell("settings get system font_scale").trim()
        shell("wm density $DENSITY_DPI")
        shell("wm size ${viewport.widthDp * SCALE}x${viewport.heightDp * SCALE}")
        shell("settings put system font_scale ${viewport.fontScale}")
        val want = "Override size: ${viewport.widthDp * SCALE}x${viewport.heightDp * SCALE}"
        val end = System.currentTimeMillis() + SETTLE_MS
        while (want !in shell("wm size") && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        check(want in shell("wm size")) { "the display did not take $want: ${shell("wm size")}" }
        settleFont("settings put system font_scale ${viewport.fontScale}", viewport.fontScale)
        Thread.sleep(POLL_MS * 2) // the configuration change reaches the windows
    }

    override fun after() {
        val before = fontBefore ?: return // nothing was applied
        shell("wm size reset")
        shell("wm density reset")
        val unset = before == "null" || before.isEmpty()
        val reset = if (unset) "settings delete system font_scale" else "settings put system font_scale $before"
        shell(reset)
        settleFont(reset, before.toFloatOrNull() ?: 1f)
        fontBefore = null
    }

    /**
     * Runs [command] again while the font scale setting is not [scale], until the setting and the configuration of
     * the app process have both held [scale] for [STABLE_MS]. Every persistent font scale change makes the platform
     * write its scale back into `font_scale` later, on its own handler, so the write-back of the previous test's reset
     * (1.0) can land after this test's `put` and leave the setting, and every process, at 1.0 for good (api36 probe:
     * put 2.0 at 34 ms, back to 1.0 at 775 ms, still 1.0 after 8 s; KB `font-scale-setting-write-back-race.md`).
     */
    private fun settleFont(
        command: String,
        scale: Float,
    ) {
        val end = System.currentTimeMillis() + FONT_MS
        var heldSince = 0L
        while (System.currentTimeMillis() < end) {
            val now = System.currentTimeMillis()
            val setting = settingScale()
            if (setting != scale) shell(command)
            val held = setting == scale && processScale() == scale
            if (!held) heldSince = 0L
            if (held && heldSince == 0L) heldSince = now
            if (held && now - heldSince >= STABLE_MS) return
            Thread.sleep(POLL_MS)
        }
        val last = settingScale()
        val process = processScale()
        error("after $FONT_MS ms the font scale setting is $last and the app process has $process, not $scale")
    }

    private fun settingScale(): Float = shell("settings get system font_scale").trim().toFloatOrNull() ?: 1f

    private fun processScale(): Float {
        val app = instrumentation.targetContext.applicationContext
        return app.resources.configuration.fontScale
    }

    /** Runs a shell command as the shell user and returns its output (read to the end, so the command has finished). */
    fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().decodeToString()
        }

    private companion object {
        const val DENSITY_DPI = 320
        const val SCALE = 2
        const val SETTLE_MS = 5_000L
        const val FONT_MS = 15_000L
        const val STABLE_MS = 750L
        const val POLL_MS = 250L
    }
}
