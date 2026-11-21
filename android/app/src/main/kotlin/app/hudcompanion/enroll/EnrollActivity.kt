// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.enroll.EnrolScreenState.AskNewLink
import app.hudcompanion.enroll.EnrolScreenState.Busy
import app.hudcompanion.enroll.EnrolScreenState.ConfirmHost
import app.hudcompanion.enroll.EnrolScreenState.Enrolled
import app.hudcompanion.enroll.EnrolScreenState.Failed
import app.hudcompanion.enroll.EnrolScreenState.Input
import app.hudcompanion.enroll.EnrolScreenState.NotUsable
import app.hudcompanion.enroll.EnrolScreenState.ReEnrolConfirm
import app.hudcompanion.enroll.EnrolScreenState.StartupFailed
import app.hudcompanion.enroll.EnrolScreenState.Success
import app.hudcompanion.enroll.EnrolScreenState.Waiting
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.enroll.PastedEnrolment
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.NotificationPermission
import app.hudcompanion.service.askAtEnrolSuccess
import app.hudcompanion.shell.MainActivity
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.shell.fitSystemBars
import app.hudcompanion.uitokens.generated.Space
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The enrolment screen (`wayfinch://enroll`, T1.23k, T1.23l). The window is secure before the first frame and in every
 * state (the payload and the fingerprint are screen secrets). It reads the link from the intent's data alone and
 * parses it once with the T1.23a parser; the button shows the host of that one output and a tap hands that same output
 * to the process-wide [EnrolHolder]. The start-up check runs first and the tap stays disabled until it returned (SEC
 * T1.23n I-3); a marker on disk shows "in progress" (SEC T1.23k0 I-5), a starter that throws before the tap shows the
 * storage error (SEC T1.23k0 I-3). After the tap the screen shows the attempt's state: waiting with the key's
 * fingerprint, then its result; a recreated screen re-attaches to the held attempt, a process kill parses the intent
 * again. The payload is kept in no file and not in the saved state. T1.23m adds the guards: the button drops covered
 * touches (SAT-PL-42), a tap while another payload's attempt runs shows "already in progress" (SAT-PL-49) and an
 * enrolled phone confirms the re-enrolment first (SAT-PL-4A). T1.23n: without `intent.data` the screen shows a paste
 * field (its text in memory only) whose text goes through the same parse and confirm; once the attempt ended, a primary
 * clip equal to the pasted text is cleared when a screen of that attempt has window focus (SAT-PL-48; the text is held
 * by the attempt, B-1); a non-null start-up check result is shown instead of the
 * payload (a kill during an attempt: "did not finish", nothing sent). M45c: the tap first starts the app's foreground
 * service (`service/LinkService`), which keeps the process while the attempt waits, and a new screen without saved
 * state (opened again from the launcher after Home) attaches to the held attempt ([EnrolHolder.forNewScreen]).
 */
class EnrollActivity :
    Activity(),
    ScreenCapture.AlwaysSecure {
    private val work: ExecutorService = Executors.newSingleThreadExecutor()
    private lateinit var starter: EnrolStarter
    private val keeper by lazy { LinkService.keeper(this) }
    private val message by lazy { TextView(this) }
    private val title by lazy { TextView(this).apply { setText(R.string.app_enrol_title) } }
    private val field by lazy { pasteField() }
    private val enrol by lazy { Button(this).apply { setOnClickListener { onTap() } }.also(::dropObscuredTouches) }
    private var state: EnrolScreenState = NotUsable
    private var run: EnrolRun? = null
    private val clip = PastedClip(this)
    private val shows: (EnrolScreenState) -> Unit = { next -> runOnUiThread { if (!isDestroyed) show(next) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        starter = EnrolStarter.of(this)
        setContentView(column(title, message, field, enrol).fitSystemBars())
        val link = intent.data?.toString()
        val parsed = link?.let { EnrolmentPayload.parse(it) as? EnrolmentPayload.Parsed }
        val saved = EnrolHolder.current()?.takeIf { it.id == savedInstanceState?.getInt(RUN_KEY) }
        val held = saved ?: EnrolHolder.forNewScreen(link != null, parsed).takeIf { savedInstanceState == null }
        if (held != null) return follow(held) // the held attempt (M45c: also from a new screen): no second attempt
        show(if (link == null) Input(ready = false) else parsed?.let { ConfirmHost(it, ready = false) } ?: NotUsable)
        offMain { starter.opening(link, parsed) }
    }

    /** Only the attempt's number, so a recreated screen finds its own attempt; never the payload (T1.23k). */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        run?.let { outState.putInt(RUN_KEY, it.id) }
    }

    /** SAT-PL-48 (B-1): an app without window focus reads a null clip, so the clear of an ended attempt runs here. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            clip.clearEnded(run)
            askNotification(run, state) // a success that arrived while the screen was away is asked when it is back
        }
    }

    override fun onDestroy() {
        work.shutdown()
        run?.let {
            it.detach(shows)
            if (isFinishing) EnrolHolder.release(it) // an ended attempt is left; a running one stays held
        }
        super.onDestroy()
    }

    /**
     * One tap, one attempt: the first tap attaches to the held attempt, whose waiting state hides the button. An
     * enrolled phone confirms first (SAT-PL-4A); another payload's running attempt shows "already in progress"
     * (SAT-PL-49) and the tap sends nothing.
     */
    private fun onTap() {
        val now = state
        if ((now as? ConfirmHost)?.ready == false || (now as? Input)?.ready == false) return
        when (now) {
            is Input -> {
                usePasted()
            }

            is ConfirmHost -> {
                if (now.enrolled) {
                    show(ReEnrolConfirm(now.parsed))
                } else {
                    follow(EnrolHolder.start(starter, now.parsed, keeper))
                }
            }

            is ReEnrolConfirm -> {
                follow(EnrolHolder.start(starter, now.parsed, keeper))
            }

            is Success, Enrolled -> {
                openApp()
            }

            else -> {
                Unit
            }
        }
    }

    /**
     * "Paste": the field's text (else the primary clip's) goes through [PastedEnrolment] (the one link of a copied chat
     * message, M45), then the same confirm. A refusal shows the input again with its reason, so the user can retry.
     */
    private fun usePasted() {
        val text = field.text.toString().takeIf { it.isNotBlank() } ?: clip.primary().orEmpty()
        field.text.clear()
        val (parsed, reason) = PastedEnrolment.parsedOrReason(text)
        val reenrol = (state as? Input)?.reenrol == true
        if (parsed == null) return show(Input(ready = true, refused = reason, reenrol = reenrol))
        clip.text = text
        show(ConfirmHost(parsed, ready = false))
        offMain { ConfirmHost(parsed, ready = true, enrolled = starter.enrolled()) }
    }

    /** Shows [held]'s state from now on; null (another payload's attempt runs, SAT-PL-49) shows "in progress". */
    private fun follow(held: EnrolRun?) {
        if (held == null) return show(Busy)
        clip.handTo(held)
        run = held
        held.attach(shows)
    }

    /** SAT-PL-4B: after the device id was shown, the app opens and this screen (and its attempt) is left. */
    private fun openApp() {
        run?.let { EnrolHolder.release(it) }
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun show(next: EnrolScreenState) {
        state = next
        val reenrol = (next as? Input)?.reenrol == true // RE-1 step 2 (T1.376a): mode from the stored identity
        title.setText(if (reenrol) R.string.app_reenrol_title else R.string.app_enrol_title)
        clip.clearEnded(run) // SAT-PL-48: the attempt ended; at once if focused, else on the next focus
        message.text = stateText(next)
        message.visibility = if (next is ConfirmHost) View.GONE else View.VISIBLE
        field.visibility = if (next is Input) View.VISIBLE else View.GONE
        val button = buttonText(next)
        enrol.visibility = if (button == null) View.GONE else View.VISIBLE
        enrol.isEnabled = (next as? ConfirmHost)?.ready ?: (next as? Input)?.ready ?: (button != null)
        enrol.text = button.orEmpty()
        askNotification(run, next)
    }

    /** Runs [step] on the screen's worker and shows its state; anything it throws shows the storage error. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // reason: fails closed; no message is shown or logged
    private fun offMain(step: () -> EnrolScreenState) =
        work.execute {
            val next =
                try {
                    step()
                } catch (e: Exception) {
                    Failed
                }
            runOnUiThread { if (!isDestroyed && run == null) show(next) } // an attached attempt owns the screen
        }

    private companion object {
        const val RUN_KEY = "enrol_run"
    }
}

/**
 * T1.23n: a non-null start-up check result (T1.23h) in place of the payload. A start-up `Stored` has no device id
 * (T1.23h), so only the fixed "enrolled" text; anything else is a killed attempt: re-enrol with a new link (SEC N-a).
 */
private fun afterRestart(result: EnrolResult): EnrolScreenState =
    if (result is EnrolResult.Stored) Enrolled else StartupFailed

/**
 * The state after the start-up check of a screen opened with [link] (null: the paste input) and its one parse
 * [parsed]; a non-null check result comes first, so the payload waits until the user left that state (T1.23n).
 * B3 (SEC-SPEC-06, until the other-server screen PS-12b exists): a LINK opened while enrolled that names another
 * server (origin OR pins) is refused as not usable: no confirm, no attempt, no key, no marker. A pasted code is not a
 * stray link (the user is in the app) and keeps the re-enrol confirm.
 */
private fun EnrolStarter.opening(
    link: String?,
    parsed: EnrolmentPayload.Parsed?,
): EnrolScreenState {
    val leftOver = startupCheck()
    return when {
        leftOver != null -> afterRestart(leftOver)
        link != null && parsed == null -> NotUsable
        inProgress() -> Busy
        parsed == null -> Input(ready = true, reenrol = enrolled())
        else -> confirmOrRefuse(parsed, fromLink = link != null)
    }
}

/** B3 (SEC-SPEC-06): an enrolled phone refuses a LINK for another server; else the host confirm (stored mode). */
private fun EnrolStarter.confirmOrRefuse(
    parsed: EnrolmentPayload.Parsed,
    fromLink: Boolean,
): EnrolScreenState {
    val enrolled = enrolled()
    return if (enrolled && fromLink && otherServer(parsed)) NotUsable else ConfirmHost(parsed, true, enrolled)
}

/** The paste field (T1.23n): no saved state, no suggestions, no learning by the keyboard (the code is a secret). */
private fun Activity.pasteField(): EditText =
    EditText(this).apply {
        setHint(R.string.app_enrol_field)
        isSaveEnabled = false
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

/**
 * SAT-PL-48 (T1.23n): [text] is the pasted text until the tap hands it to its attempt ([handTo]), in memory only.
 * [clearEnded] runs once that attempt ended and this screen has window focus (an unfocused app reads a null clip,
 * B-1); it clears the primary clip only while it still equals that text (a clip copied since then stays) and drops the
 * held text only after that focused read. Still open: Back during the wait or a process death leaves no screen of the
 * attempt, so nothing clears the clip then (SEC I-5).
 */
private class PastedClip(
    private val activity: Activity,
) {
    var text: String? = null

    fun primary(): String? =
        clips()
            ?.primaryClip
            ?.getItemAt(0)
            ?.coerceToText(activity)
            ?.toString()

    fun handTo(run: EnrolRun) {
        text?.let { run.pasted = it }
        text = null
    }

    fun clearEnded(run: EnrolRun?) {
        val pasted = run?.takeIf { it.state !is Waiting }?.pasted
        if (pasted == null || !activity.hasWindowFocus()) return // an unfocused read gives null: keep it for the focus
        if (primary() == pasted) clips()?.clearPrimaryClip()
        run?.pasted = null
    }

    private fun clips(): ClipboardManager? = activity.getSystemService(ClipboardManager::class.java)
}

/**
 * The screen's content: the title, then the message, paste field and the one button, as one block centred
 * vertically. The scroll view fills the viewport, so a short block is centred and a tall one (large font, open
 * keyboard) scrolls; the caller adds the system-bar insets to the scroll view.
 */
private fun Activity.column(vararg views: View): ScrollView {
    val pad = (Space.Phone.M_DP * resources.displayMetrics.density).toInt()
    val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    column.gravity = Gravity.CENTER_VERTICAL
    column.setPadding(pad, pad, pad, pad)
    views.forEach { column.addView(it) }
    return ScrollView(this).apply {
        isFillViewport = true
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        addView(column, ViewGroup.LayoutParams(match, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}

/**
 * SAT-PL-42 (T1.23m; REV I-6 of T1.23l): the one button of the screen ("Enrol at", the re-enrol confirm, "Continue")
 * drops a touch whose window was fully or partly covered by another window, so an overlay cannot tap it.
 */
@SuppressLint("ClickableViewAccessibility") // reason: drops covered touches only; a plain tap still clicks
private fun dropObscuredTouches(button: Button) {
    button.filterTouchesWhenObscured = true
    button.setOnTouchListener { _, event -> event.flags and OBSCURED != 0 }
}

private const val OBSCURED = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED

/**
 * T1.345 (operator 2026-11-04): the one in-context `POST_NOTIFICATIONS` ask is made on the success screen, right
 * after the link turned itself on; once per attempt, only while this screen has the window focus. Allowed or refused,
 * nothing else changes (the link runs); a refusal is picked up by the Settings -> Link fallback and by Home's line.
 */
private fun Activity.askNotification(
    attempt: EnrolRun?,
    shown: EnrolScreenState,
) {
    val permission = NotificationPermission.of()
    if (attempt == null || !hasWindowFocus()) return
    if (!askAtEnrolSuccess(shown, permission.granted(this), attempt.notificationAsked)) return
    attempt.notificationAsked = true
    permission.request(this, REQUEST_NOTIFICATIONS)
}

private const val REQUEST_NOTIFICATIONS = 345

/** The message line of [next] (fixed texts only; the host is on the button). */
private fun Activity.stateText(next: EnrolScreenState): String =
    when (next) {
        is ConfirmHost -> ""
        is Input -> inputText(next.refused, next.reenrol)
        is ReEnrolConfirm -> getString(R.string.app_enrol_reenrol_confirm)
        NotUsable -> getString(R.string.app_enrol_not_usable)
        Busy -> getString(R.string.app_enrol_in_progress)
        Failed -> getString(R.string.app_enrol_storage_error)
        else -> resultText(next)
    }

/** The message line of a state after a tap or after the start-up check. */
private fun Activity.resultText(next: EnrolScreenState): String =
    when (next) {
        is Waiting -> waitingText(next.fingerprint)
        is Success -> getString(R.string.app_enrol_success, next.deviceId, next.fingerprint)
        Enrolled -> getString(R.string.app_enrol_enrolled)
        StartupFailed -> getString(R.string.app_enrol_startup_failed)
        AskNewLink -> getString(R.string.app_enrol_ask_new_link)
        else -> getString(R.string.app_enrol_failed)
    }

/** The button of [next], or null when the state has none. */
private fun Activity.buttonText(next: EnrolScreenState): String? =
    when (next) {
        is Input -> getString(R.string.app_enrol_paste)
        is ConfirmHost -> getString(R.string.app_enrol_at, next.parsed.host)
        is ReEnrolConfirm -> getString(R.string.app_enrol_reenrol_at, next.parsed.host)
        is Success, Enrolled -> getString(R.string.app_action_continue)
        else -> null
    }
