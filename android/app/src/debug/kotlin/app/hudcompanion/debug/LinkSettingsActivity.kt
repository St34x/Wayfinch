// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.debug.proto.ProtoProcess
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.enroll.EnrollActivity
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkWish
import app.hudcompanion.service.NotificationPermission
import app.hudcompanion.service.askAtSettings
import app.hudcompanion.service.boot.BootOptIn
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.shell.fitSystemBars
import app.hudcompanion.uitokens.generated.Space
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The Settings page `PH61-link` of this build (T1.345, operator 2026-11-03): the one place with the `Link` switch. On
 * sets the wish and starts [LinkService] from this visible screen; off is [LinkService.stop], which clears the wish and
 * closes the link. The switch is enabled only for an enrolled, not revoked phone. The notification permission is asked
 * on the enrolment success screen; this page is only the fallback and asks once, in context, when it opens (or the
 * switch is turned on) with the link on and the permission missing; a refusal changes nothing (the service runs).
 * Not exported, no intent filter; the stopped banner on Home opens it. T1.371 [operator 2026-11-04]: the
 * "Allow screenshots" switch (off by default) is stored by `ScreenCapture`; every screen reads it when it opens, and
 * this page re-applies it to itself at once. T1.346: the "Start after restart" switch (PS-41 row 7; off by default,
 * enabled like the `Link` switch) stores the boot / update opt-in that `BootRestartReceiver` reads; it starts nothing.
 */
class LinkSettingsActivity : Activity() {
    private val work: ExecutorService = Executors.newSingleThreadExecutor()
    private val link by lazy { Switch(this).apply { setText(R.string.app_link_switch) } }
    private val note by lazy { TextView(this).apply { setText(R.string.app_link_switch_needs_enrolment) } }
    private val boot by lazy { Switch(this).apply { setText(R.string.app_link_boot_restart) } }
    private val capture by lazy { Switch(this).apply { setText(R.string.app_settings_screenshots) } }
    private val captureHint by lazy { TextView(this).apply { setText(R.string.app_settings_screenshots_hint) } }

    /**
     * RE-1 (T1.376a): "Enrol this phone again", shown only for an enrolled phone (stored state). Step 1 is the confirm
     * dialog (`app_reenrol_confirm_*`; Cancel stays here, nothing changes; its buttons drop covered touches); Continue
     * opens the enrolment screen's paste input by an explicit intent with no extra; that screen reads the mode from the
     * stored identity itself (SEC-SPEC-07, re-enrol title and notice) and confirms the re-enrolment before anything is
     * sent.
     */
    private val reenrol by lazy {
        Button(this).apply {
            setText(R.string.app_link_reenrol)
            visibility = View.GONE
            setOnClickListener { confirmReenrol() }
        }
    }
    private var syncing = false

    /** The last RE-1 step-1 dialog (a device test reads its window flags, OPEN-S3-3). */
    internal var reenrolDialog: AlertDialog? = null
        private set

    private fun confirmReenrol() {
        val dialog =
            AlertDialog
                .Builder(this)
                .setTitle(R.string.app_reenrol_confirm_title)
                .setMessage(R.string.app_reenrol_confirm_body)
                .setPositiveButton(R.string.app_action_continue) { _, _ ->
                    startActivity(Intent(this@LinkSettingsActivity, EnrollActivity::class.java))
                }.setNegativeButton(R.string.app_action_cancel, null)
                .create()
        ScreenCapture.secure(dialog).show() // OPEN-S3-3: an enrolment dialog is always FLAG_SECURE
        reenrolDialog = dialog
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE).forEach {
            dialog.getButton(it)?.filterTouchesWhenObscured = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        setTitle(R.string.app_link_settings_title)
        val hint = TextView(this).apply { setText(R.string.app_link_notification_hint) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pad = (Space.Phone.M_DP * resources.displayMetrics.density).toInt()
        column.setPadding(pad, pad, pad, pad)
        listOf(link, hint, boot, note, reenrol, capture, captureHint).forEach { column.addView(it) }
        column.spaceChildren(DiagnosticLayout.BLOCK_GAP_DP) // T1.456: 16 dp between the controls, from the token
        setContentView(column.fitSystemBars())
        link.setOnCheckedChangeListener { _, on -> if (!syncing) turned(on) }
        link.isEnabled = false
        boot.setOnCheckedChangeListener { _, on -> if (!syncing) BootOptIn(this).enabled = on }
        boot.isEnabled = false
        note.visibility = TextView.GONE
        capture.isChecked = ScreenCapture.allowed(this)
        capture.setOnCheckedChangeListener { _, on -> if (!syncing) captureTurned(on) }
    }

    /** SEC N2: a failed save is shown (the hint says so) and the switch goes back to the stored value. */
    private fun captureTurned(on: Boolean) {
        val saved = ScreenCapture.setAllowed(this, on)
        ScreenCapture.refresh(this) // live on this page; the other screens when they open or come back
        val text = if (saved) R.string.app_settings_screenshots_hint else R.string.app_settings_screenshots_failed
        captureHint.setText(text)
        if (saved) return
        syncing = true
        capture.isChecked = ScreenCapture.allowed(this)
        syncing = false
    }

    override fun onResume() {
        super.onResume()
        syncing = true
        link.isChecked = LinkWish(this).wanted
        boot.isChecked = BootOptIn(this).enabled
        syncing = false
        askNotificationOnce()
        val starter = EnrolStarter.of(this)
        val revoked =
            ProtoProcess
                .controller(this)
                .ui.value.revoked
        work.execute {
            val usable = !revoked && runCatching { starter.enrolled() }.getOrDefault(false)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                link.isEnabled = usable
                boot.isEnabled = usable
                note.visibility = if (usable) TextView.GONE else TextView.VISIBLE
                reenrol.visibility = if (usable) View.VISIBLE else View.GONE
            }
        }
    }

    override fun onDestroy() {
        work.shutdown()
        super.onDestroy()
    }

    private fun turned(on: Boolean) {
        if (!on) {
            LinkService.stop(this)
        } else if (LinkService.startLink(this)) {
            askNotificationOnce()
        } else {
            syncing = true // the platform refused the start: the wish is back to off, so is the switch
            link.isChecked = false
            syncing = false
        }
    }

    /**
     * The fallback of the enrolment success screen's ask (operator 2026-11-04): with the link on and the permission
     * still missing the system dialog is shown once, here, when the page opens or when the switch is turned on; never
     * again from this page (the flag), never when the permission is held.
     */
    private fun askNotificationOnce() {
        val permission = NotificationPermission.of()
        if (askAtSettings(LinkWish(this).wanted, permission.granted(this), LinkWish(this))) {
            permission.request(this, REQUEST_NOTIFICATIONS)
        }
    }

    private companion object {
        const val REQUEST_NOTIFICATIONS = 345
    }
}
