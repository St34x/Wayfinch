// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.conversation.ConversationEntry
import app.hudcompanion.debug.AboutActivity
import app.hudcompanion.debug.DiagnosticLayout
import app.hudcompanion.debug.LinkSettingsActivity
import app.hudcompanion.debug.ReEnrolRoute
import app.hudcompanion.debug.spaceChildren
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.service.LinkStartOnOpen
import app.hudcompanion.service.LinkWish
import app.hudcompanion.service.LinkWord
import app.hudcompanion.service.linkWord
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.shell.fitSystemBars
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The debug-only Prototype screen (T1.245, PROTO-A): type a question, read the answer on the phone and on the glasses.
 * `src/debug/` only, not exported, no intent filter, reached from the start screen (M45) and the About screen, which
 * it opens from a button. `ScreenCapture` keeps the content out of screenshots and the recents thumbnail unless
 * Settings allows screenshots (T1.371). Answers are plain `TextView` text: no link detection, no Markdown, no HTML.
 * The screen holds no state of its own beyond the
 * views: [ProtoController] owns the link and the glasses and outlives the activity. This class logs nothing.
 */
class PrototypeActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var controller: ProtoController
    private lateinit var views: ProtoViews
    private lateinit var scroll: ScrollView
    private var lastHeld: String? = null
    private var drawn: List<ConversationEntry>? = null

    /** T1.371: a revoked link opens the enrolment screen (the identity is already wiped). */
    private val reEnrol = ReEnrolRoute(this)

    /** T1.376b: the action banner with Try again and Enrol again (R3-4). */
    private lateinit var banner: HomeBanner

    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        controller = ProtoProcess.controller(this)
        banner = HomeBanner(this, controller) { LinkStartOnOpen.onVisible(this) } // the open's start, from a tap
        views = ProtoViews(this, banner.card.view)
        scroll = ScrollView(this).apply { addView(views.column) }
        // T1.373: the Settings button sits under the scroll view, not in it: a long conversation cannot push it away
        val screen =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                addView(views.settings)
            }
        setContentView(screen.fitSystemBars())
        views.input.addTextChangedListener(
            object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = enableSend()

                override fun beforeTextChanged(
                    s: CharSequence?,
                    start: Int,
                    count: Int,
                    after: Int,
                ) = Unit

                override fun onTextChanged(
                    s: CharSequence?,
                    start: Int,
                    before: Int,
                    count: Int,
                ) = Unit
            },
        )
        views.send.setOnClickListener { controller.send(views.input.text.toString()) }
        views.connect.setOnClickListener { connectGlasses() }
        views.cancel.setOnClickListener { controller.cancelGlasses() }
        views.forget.setOnClickListener { controller.forgetGlasses() }
        views.about.setOnClickListener { startActivity(Intent(this, AboutActivity::class.java)) }
        // T1.345 (operator 2026-11-03): this screen has no link switch. The stopped warning, the notification line and
        // the interim Settings button only open Settings; its Link switch is the one place that turns the link on or
        // off. T1.376b's Try again ([HomeBanner]) never writes the wish: one attempt of the running link, or the
        // service start of an open while the wish is on.
        val toSettings = Intent(this, LinkSettingsActivity::class.java)
        views.stopped.setOnClickListener { startActivity(toSettings) }
        views.settings.setOnClickListener { startActivity(toSettings) }
        views.hidden.setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
            )
        }
        scope.launch { controller.ui.collect { render(it) } }
    }

    override fun onResume() {
        super.onResume()
        render(controller.ui.value) // the wish and the notification permission change outside this screen
        LinkStartOnOpen.onVisible(this) // T1.374: the wish on and no link running -> the link starts
    }

    override fun onDestroy() {
        scope.cancel()
        reEnrol.close()
        banner.close()
        super.onDestroy()
    }

    private fun connectGlasses() {
        if (ProtoProcess.nearby.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            controller.connectGlasses()
        } else {
            requestPermissions(ProtoProcess.nearby, REQUEST_NEARBY)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        if (requestCode == REQUEST_NEARBY && granted) controller.connectGlasses()
    }

    private fun enableSend() {
        views.send.isEnabled = controller.canSend(views.input.text.toString())
    }

    private fun render(ui: ProtoUi) {
        reEnrol.check(ui.revoked)
        val wanted = LinkWish(this).wanted
        views.link.text = getString(linkWord(wanted, ui.available, ui.link).label)
        // PH26: a warning only; no button, no switch, a tap opens Settings -> Link
        views.stopped.visibility = if (wanted) View.GONE else View.VISIBLE
        val noticeHidden = wanted && !getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        views.hidden.visibility = if (noticeHidden) View.VISIBLE else View.GONE
        banner.update(ui, wanted)
        views.glasses.text = ui.glassesLine(this)
        drawHistory(ui.entries)
        views.sent.visibility = if (ui.sentId != null && ui.held != null) View.VISIBLE else View.GONE
        views.refusal.text = ui.refusal?.let { getString(R.string.proto_refused, it) }.orEmpty()
        views.refusal.visibility = if (ui.refusal != null) View.VISIBLE else View.GONE
        views.cancel.visibility = if (ui.glasses == GlassesTextState.CONNECTING) View.VISIBLE else View.GONE
        views.forgetFailed.visibility = if (ui.forgetFailed) View.VISIBLE else View.GONE
        keepField(ui)
        enableSend()
    }

    /**
     * The entries as plain rows, oldest first. Redrawn only when the controller handed over a new list; then the
     * scroll view goes to the newest row. Each row is literal text: no link detection, no Markdown, no HTML.
     */
    private fun drawHistory(entries: List<ConversationEntry>) {
        if (entries === drawn) return
        drawn = entries
        views.history.removeAllViews()
        entries.forEach { views.history.addView(row(it)) }
        views.history.spaceChildren(DiagnosticLayout.PROBE_GAP_DP)
        scroll.post { scroll.scrollTo(0, scroll.scrollYToShowBottomOf(views.history, views.column)) }
    }

    private fun row(entry: ConversationEntry): TextView =
        TextView(this).apply {
            val role = if (entry.asked) R.string.proto_entry_asked else R.string.proto_entry_answer
            text = entry.text
            contentDescription = getString(role, entry.text)
            if (entry.asked) setTypeface(typeface, Typeface.ITALIC)
        }

    /** The sent text stays in the field until an answer arrives; a recreated screen gets it back. */
    private fun keepField(ui: ProtoUi) {
        val held = ui.held
        if (held != null && views.input.text.isEmpty()) views.input.setText(held)
        if (held == null && lastHeld != null) views.input.setText("")
        lastHeld = held
    }

    private companion object {
        const val REQUEST_NEARBY = 245
    }
}

/** T1.372: after a Forget that took, no glasses are saved and none is connected (the Android bond stays). */
private fun ProtoUi.glassesLine(activity: Activity): String =
    if (glassesForgotten && glasses == GlassesTextState.DISCONNECTED) {
        activity.getString(R.string.proto_glasses_forgotten)
    } else {
        activity.getString(R.string.proto_glasses_state, glasses.name)
    }

/** The string of Home's status word (T1.345). */
internal val LinkWord.label: Int
    get() =
        when (this) {
            LinkWord.UP -> R.string.app_link_status_up
            LinkWord.RECONNECTING -> R.string.app_link_status_reconnecting
            LinkWord.DOWN -> R.string.app_link_status_down
            LinkWord.OFF -> R.string.app_link_status_off
            LinkWord.STOPPED -> R.string.app_link_status_not_running
        }

/**
 * The scroll offset that puts the bottom of [target] (a child of [column], the scroll view's only child) on the bottom
 * edge of the visible part of this scroll view. The scroll view is padded by the system bars and the keyboard
 * (`fitSystemBars`) and its content is drawn inside that padding, so the visible part is
 * `height - paddingTop - paddingBottom` tall, not `height`.
 */
private fun ScrollView.scrollYToShowBottomOf(
    target: View,
    column: View,
): Int = (column.top + target.bottom - (height - paddingTop - paddingBottom)).coerceAtLeast(0)

/** The views of the screen, built in code like the About screen (no layout resource, no hard-coded colour or size). */
private class ProtoViews(
    activity: Activity,
    banner: View,
) {
    val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    val link = TextView(activity)
    val stopped = TextView(activity).apply { setText(R.string.app_home_service_stopped) }
    val hidden = TextView(activity).apply { setText(R.string.app_home_notification_hidden) }
    val glasses = TextView(activity)
    val input = EditText(activity).apply { setHint(R.string.proto_hint) }
    val send = Button(activity).apply { setText(R.string.proto_send) }
    val sent = TextView(activity).apply { setText(R.string.proto_sent) }
    val refusal = TextView(activity)
    val history = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    val connect = Button(activity).apply { setText(R.string.proto_connect_glasses) }
    val cancel = Button(activity).apply { setText(R.string.proto_cancel) }
    val forget = Button(activity).apply { setText(R.string.proto_forget_glasses) }
    val forgetFailed = TextView(activity).apply { setText(R.string.proto_forget_failed) }
    val about = Button(activity).apply { setText(R.string.proto_about) }

    /**
     * Interim (T1.373): stands in for the Settings tab until the bottom bar exists, then goes (T1.400). Always shown,
     * in every link state; it only navigates. It is not a child of [column]: the activity puts it in a fixed row under
     * the scroll view (like the bottom bar PS-20), so it is on screen however long the conversation is. Touch target,
     * gap above and bottom margin come from the design tokens; its side margins are the column's padding token
     * (`Space.Phone.M_DP`), so its edges line up with the buttons above.
     */
    val settings =
        Button(activity).apply {
            setText(R.string.app_home_settings)
            val density = activity.resources.displayMetrics.density
            minimumHeight = (Size.Phone.TOUCH_MIN_DP * density).toInt()
            val side = (Space.Phone.M_DP * density).toInt()
            val bottom = (Space.Phone.L_DP * density).toInt()
            layoutParams =
                LinearLayout
                    .LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { setMargins(side, (Space.Phone.S_DP * density).toInt(), side, bottom) }
        }

    init {
        val pad = (Space.Phone.M_DP * activity.resources.displayMetrics.density).toInt()
        column.setPadding(pad, pad, pad, pad)
        listOf(
            link,
            stopped,
            hidden,
            banner,
            glasses,
            input,
            send,
            sent,
            refusal,
            history,
            connect,
            cancel,
            forget,
            forgetFailed,
            about,
        ).forEach { column.addView(it) }
        column.spaceChildren(DiagnosticLayout.BLOCK_GAP_DP) // T1.456: 16 dp between the controls, from the token
        listOf(stopped, hidden, sent, refusal, cancel, forgetFailed).forEach { it.visibility = View.GONE }
        send.isEnabled = false
    }
}
