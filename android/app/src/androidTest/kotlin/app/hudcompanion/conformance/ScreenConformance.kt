// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conformance

import android.app.Activity
import android.graphics.Bitmap
import android.util.Base64
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File

/** What one [ScreenConformance.inspect] call saw: [label] names screen, viewport and the configuration it had. */
class Report(
    val label: String,
    val boxes: List<Box>,
    val findings: List<Finding>,
    val shot: File,
) {
    val targets: Int get() = boxes.count { it.kind == Box.Kind.TARGET }

    fun has(rule: ConformanceRule): Boolean = findings.any { it.rule == rule }

    fun summary(): String =
        "$label: ${boxes.size} boxes, $targets targets, ${findings.size} findings" +
            findings.joinToString("") { "\n  $it" }

    /** Fails with the whole summary when any rule is broken. */
    fun assertConforms() {
        if (findings.isNotEmpty()) throw AssertionError(summary())
    }
}

/**
 * The conformance helper (T1.380). One call per screen state: measures the view tree of the open activity against
 * UX-APP-103 / UX-APP-113, saves ONE screenshot and returns a [Report]. The window must already have the viewport:
 * set it with [DisplayRig.apply] before the activity opens; the report states the width and font scale the
 * configuration really had, and [inspect] fails when they differ from the viewport asked for.
 *
 * Screenshot recipe: the PNG goes to `<external files dir>/additional_test_output/<screen>-<viewport>.png` and, with
 * `logcat = true`, as base64 lines `T1380SHOT <name> <i> <chunk>` plus `T1380SHOT <name> end <length>` on stdout
 * (KB `build-host-emulator-screenshots-via-logcat`). A window with FLAG_SECURE (the enrolment screens; every screen
 * unless `ScreenCapture.setAllowed(target, true)`) comes out black: set the switch before the activity opens.
 * The report also goes to `<name>.txt` beside the PNG and to stdout as `T1380 <summary>`.
 */
class ScreenConformance {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    fun inspect(
        activity: Activity,
        screen: String,
        viewport: Viewport,
        logcat: Boolean = false,
    ): Report {
        Thread.sleep(SETTLE_MS) // layout, insets and the first frame
        instrumentation.waitForIdleSync()
        val applied = confirmViewport(activity, viewport)
        val decor = activity.window.decorView
        var boxes = emptyList<Box>()
        instrumentation.runOnMainSync {
            boxes = ViewTreeBoxes.collect(activity.findViewById<View>(android.R.id.content), decor)
        }
        val density = activity.resources.displayMetrics.density
        val findings = GeometryRules.check(boxes, decor.width / density, decor.height / density)
        val name = "$screen-${viewport.label}"
        val report = Report("$screen @ ${viewport.label} ($applied)", boxes, findings, shoot(name, logcat))
        File(report.shot.parentFile, "$name.txt").writeText(report.summary())
        println("T1380 ${report.summary()}")
        return report
    }

    private fun confirmViewport(
        activity: Activity,
        viewport: Viewport,
    ): String {
        val config = activity.resources.configuration
        val applied = "${config.screenWidthDp}dp wide, font ${config.fontScale}"
        check(config.screenWidthDp == viewport.widthDp && config.fontScale == viewport.fontScale) {
            "the window is $applied, not ${viewport.label}: apply the viewport before the activity opens"
        }
        return applied
    }

    /** One screenshot of the whole screen, to a PNG file; [logcat] also prints it as base64 chunks. */
    fun shoot(
        name: String,
        logcat: Boolean = false,
    ): File {
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "no screenshot" }
        val bytes =
            ByteArrayOutputStream()
                .also {
                    bitmap.compress(
                        Bitmap.CompressFormat.PNG,
                        PNG_QUALITY,
                        it,
                    )
                }.toByteArray()
        val dir =
            File(
                instrumentation.targetContext.getExternalFilesDir(null),
                "additional_test_output",
            ).apply { mkdirs() }
        val file = File(dir, "$name.png").apply { writeBytes(bytes) }
        if (logcat) {
            val text = Base64.encodeToString(bytes, Base64.NO_WRAP)
            text.chunked(CHUNK).forEachIndexed { i, part -> println("$SHOT_TAG $name $i $part") }
            println("$SHOT_TAG $name end ${text.length}")
        }
        return file
    }

    private companion object {
        const val SHOT_TAG = "T1380SHOT"
        const val CHUNK = 3000
        const val PNG_QUALITY = 100
        const val SETTLE_MS = 1_000L
    }
}
