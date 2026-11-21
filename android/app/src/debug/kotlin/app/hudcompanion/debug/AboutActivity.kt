// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitButton
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.state.GlassesMirrorProcess
import java.io.File

/**
 * Debug About screen, "About this build" on the Debug page (T1.246; `src/debug/` only, so it is in `debug` and
 * `prototype` and never in `release`): the glasses mirror read-out, version, commit, SHA-256 of the installed APK file,
 * the signing certificate next to the pinned one, and "Export logs". T1.456 (Q23, operator 2026-11-14): it is a
 * [PageFrame] (app bar, system bar insets, 16 dp from both edges, 24 dp between sections) and holds no button that
 * drives a step. SET-1 (operator 2026-11-17): the old prototype texts are gone (the live state block, the glasses step
 * script, the "not tested here" text and the Open prototype button); the one button is "Export logs". A log ring that
 * cannot be written (full storage) adds a row saying so instead of closing the screen. The APK file is hashed on the
 * main thread when the screen opens, accepted for a debug-only screen.
 */
class AboutActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var mirror: TextView? = null
    private val tick =
        object : Runnable {
            override fun run() {
                mirror?.text = mirrorText()
                handler.postDelayed(this, REFRESH_MS)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        val ring = LogRing(File(filesDir, RING_FILE))
        val logged = ring.tryAppend(LogEvent(System.currentTimeMillis(), LogEvent.Kind.ABOUT_OPEN, 0))
        val style = KitStyle(this)
        val page = PageFrame(this, style, getString(R.string.about_title))
        page.addSection(getString(R.string.diag_section_mirror))
        mirror = styled(style, small = true).also { page.addBlock(it) }
        page.addSection(getString(R.string.diag_section_build))
        val facts = installedFacts(this)
        rows(facts).forEach { (label, value) -> page.addBlock(row(style, label, value)) }
        if (!logged) {
            page.addBlock(row(style, getString(R.string.about_log_ring), getString(R.string.about_log_ring_failed)))
        }
        page.addSection(getString(R.string.diag_section_log))
        page.addBlock(
            KitButton(this, style, action(R.string.about_export_logs, KitButtonStyle.FILLED) { shareLogBundle(this) }),
        )
        setContentView(page)
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun action(
        label: Int,
        look: KitButtonStyle,
        run: () -> Unit,
    ) = KitAction(KitButtonSpec(getString(label), look, true)) { run() }

    /** Body text (16 / 24 sp, on-surface) or the status look (caption 12 / 16 sp, muted), both from the type tokens. */
    private fun styled(
        style: KitStyle,
        small: Boolean = false,
    ): TextView =
        if (small) {
            style.text(DiagnosticLayout.STATUS_SP, DiagnosticLayout.STATUS_LINE_SP, style.muted)
        } else {
            style.text(DiagnosticLayout.BODY_SP, DiagnosticLayout.BODY_LINE_SP, style.onSurface)
        }

    /** GS-4: the glasses mirror read-out, one line per field ([mirrorReadout]); refreshed once a second. */
    private fun mirrorText(): String {
        val words =
            MirrorWords(
                getString(R.string.diag_mirror_row),
                getString(R.string.diag_mirror_unknown),
                getString(R.string.diag_mirror_never),
            ) { seconds -> getString(R.string.diag_mirror_age, seconds) }
        val rows = mirrorReadout(GlassesMirrorProcess.holder.mirror.value, System.currentTimeMillis())
        return rows.joinToString("\n") { it.render(words) }
    }

    private fun rows(facts: AboutFacts): List<Pair<String, String>> {
        val status =
            when (pinStatus(facts.signers, facts.pin)) {
                PinStatus.SAME -> R.string.about_pin_same
                PinStatus.DIFFERENT -> R.string.about_pin_different
                PinStatus.UNSET -> R.string.about_pin_unset
            }
        return listOf(
            getString(R.string.about_version_name) to facts.versionName,
            getString(R.string.about_version_code) to facts.versionCode.toString(),
            getString(R.string.about_commit) to commitOf(facts.versionName),
            getString(R.string.about_apk_sha256) to facts.apkSha256,
            getString(R.string.about_signer_sha256) to facts.signers.joinToString("\n"),
            getString(R.string.about_pinned_signer_sha256) to facts.pin.ifEmpty { getString(R.string.about_pin_none) },
            getString(R.string.about_pin_status) to getString(status),
        )
    }

    private fun row(
        style: KitStyle,
        label: String,
        value: String,
    ): View =
        styled(style).apply {
            text = getString(R.string.about_row, label, value)
            setTextIsSelectable(true)
        }

    private companion object {
        const val REFRESH_MS = 1000L
    }
}
