// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.service.LinkService
import app.hudcompanion.uitokens.generated.Color
import app.hudcompanion.uitokens.generated.Component
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import kotlin.math.ceil

/** How long the link must be down (not connected) before an offline, fault or not-running banner shows (R3-4). */
internal const val DOWN_MS = 30_000L

/**
 * The action banner of Home (T1.376b, `10-phone-screens.md` 7.1 rows 2, 5 and 7, `20-flows-link.md` PH80-fault): its
 * title and body keys. [OFFLINE] has a second body for a phone without a network.
 */
internal enum class TryKind(
    val title: Int,
    val body: Int,
) {
    LAPSED(R.string.app_banner_lapsed_title, R.string.app_banner_lapsed_body),
    OFFLINE(R.string.app_banner_offline_title, R.string.app_banner_offline_server),
    FAULT(R.string.app_fault_title, R.string.app_fault_body),
    NOT_RUNNING(R.string.app_banner_not_running_title, R.string.app_banner_not_running),
}

/**
 * R3-4: which action banner Home shows, if any. Nothing while the wish is off (the stopped warning shows), while
 * revoked (the enrolment screen opens), connected, or in a state a tap cannot change ([QUIET]). A started link in
 * `REENROL` or `ACCESS_DENIED` shows the lapsed banner at once; every other banner needs the link down for [DOWN_MS]:
 * no running service, a refused plan or a store fault, else offline.
 */
internal fun tryKind(
    ui: ProtoUi,
    wanted: Boolean,
    running: Boolean,
    downMs: Long,
): TryKind? =
    when {
        !wanted || ui.quiet -> null
        running && ui.lapsed -> TryKind.LAPSED
        downMs < DOWN_MS -> null
        !running -> TryKind.NOT_RUNNING
        ui.link.isError || !ui.available -> TryKind.FAULT
        else -> TryKind.OFFLINE
    }

/** `UPDATE_APP`: PH24u's Try again is not wired to `retryNow()` (review T1.411 I-3); `4409`: a hold runs. */
private val QUIET = setOf(LinkState.REVOKED, LinkState.UPDATE_APP, LinkState.CONNECTED_ELSEWHERE)
private val LAPSED = setOf(LinkState.REENROL, LinkState.ACCESS_DENIED)

private val ProtoUi.quiet: Boolean get() = revoked || link.connected || link.state in QUIET

private val ProtoUi.lapsed: Boolean get() = link.started && !link.isError && link.state in LAPSED

/**
 * The card of the action recipe (7.1): padding, radius and outline from the card tokens, title and body, the failed
 * line (`app_retry_failed`, N-7), then the end-aligned row of a progress mark, "Try again" and "Enrol again", buttons
 * [Size.Phone.BUTTON_H_DP] high and [Space.GROUP_DP] apart. No icon yet (the kit card of T1.379a brings it).
 */
internal class TryAgainCard(
    activity: Activity,
) {
    private val density = activity.resources.displayMetrics.density
    val title = TextView(activity).apply { setTypeface(typeface, Typeface.BOLD) }
    val body = TextView(activity)
    val failed = TextView(activity).apply { setText(R.string.app_retry_failed) }
    val progress = ProgressBar(activity).apply { isIndeterminate = true }
    val tryAgain = button(activity, R.string.app_banner_try_again)
    val enrolAgain = button(activity, R.string.app_banner_enrol_again)
    val view = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    init {
        val pad = dp(Component.Card.PADDING_DP)
        view.setPadding(pad, pad, pad, pad)
        view.minimumHeight = dp(ACTION_CARD_MIN_DP)
        view.background =
            GradientDrawable().apply {
                cornerRadius = dp(Component.Card.RADIUS_DP).toFloat()
                setStroke(dp(Component.Card.OUTLINE_DP), Color.Phone.MUTED.toInt())
            }
        view.layoutParams = rowParams().apply { topMargin = dp(Space.GROUP_DP) }
        val row = LinearLayout(activity).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        val icon = dp(Size.Phone.ICON_DP)
        row.addView(progress, LinearLayout.LayoutParams(icon, icon).apply { marginEnd = dp(Space.GROUP_DP) })
        row.addView(tryAgain, wrap())
        row.addView(enrolAgain, wrap().apply { marginStart = dp(Space.GROUP_DP) })
        listOf(title, body, failed).forEach { view.addView(it) }
        view.addView(row, rowParams().apply { topMargin = dp(Space.CARD_DP) })
        listOf(view, failed, progress).forEach { it.visibility = View.GONE }
    }

    /** [kind] null hides the card and empties its texts; [busy] disables Try again and shows the progress mark. */
    fun show(
        kind: TryKind?,
        busy: Boolean,
        failedNow: Boolean,
        network: Boolean,
    ) {
        view.visibility = if (kind == null) View.GONE else View.VISIBLE
        if (kind == null) {
            title.text = null
            body.text = null
            return
        }
        title.setText(kind.title)
        body.setText(if (kind == TryKind.OFFLINE && !network) R.string.app_banner_offline_no_network else kind.body)
        tryAgain.isEnabled = !busy
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        failed.visibility = if (failedNow && !busy) View.VISIBLE else View.GONE
    }

    /** Rounded up: a minimum of the recipe (card 164, buttons 48) never lands a pixel short on a fractional density. */
    private fun dp(value: Int): Int = ceil(value * density).toInt()

    private fun button(
        activity: Activity,
        label: Int,
    ): Button =
        Button(activity).apply {
            setText(label)
            minimumHeight = dp(Size.Phone.BUTTON_H_DP)
        }

    private fun wrap() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LINE)

    private fun rowParams() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LINE)

    private companion object {
        /** 7.1 action recipe: card min 164 dp (no token holds it yet; the kit card of T1.379a will). */
        const val ACTION_CARD_MIN_DP = 164
        const val LINE = LinearLayout.LayoutParams.WRAP_CONTENT
    }
}

/**
 * Home's banner (T1.376b) over [card]: [update] picks the kind from the link status, the wish and whether the service
 * runs, and redraws itself when the [DOWN_MS] wait or the Try again floor ends. "Try again" (R3-5) goes through the
 * process's [TryAgain] guard: with no running service it runs [startOnOpen], the screen's own start of an open
 * (`LinkStartOnOpen.onVisible`: only while the wish is on and the phone enrolled, the wish only read), else the
 * controller's [ProtoController.tryAgainNow]; never a wipe, never an identity-store read on the tap path of a running
 * link. "Enrol again" (R3-6) opens PS-52 ([ReEnrolDialog]). Main thread only.
 */
internal class HomeBanner(
    private val screen: Activity,
    private val controller: ProtoController,
    private val gate: TryAgain = TryAgain.home,
    private val startOnOpen: () -> Unit,
) {
    val card = TryAgainCard(screen)
    private val main = Handler(Looper.getMainLooper())
    private var downSince: Long? = null
    private var shown: TryKind? = null
    private var last: Pair<ProtoUi, Boolean>? = null
    private val again = Runnable { last?.let { (ui, wanted) -> if (!screen.isDestroyed) update(ui, wanted) } }

    /** The open PS-52 dialog, dismissed with the screen ([close]). */
    var dialog: AlertDialog? = null
        private set

    init {
        card.tryAgain.setOnClickListener { tap() }
        card.enrolAgain.setOnClickListener { dialog = ReEnrolDialog.show(screen) }
    }

    fun update(
        ui: ProtoUi,
        wanted: Boolean,
    ) {
        last = ui to wanted
        main.removeCallbacks(again)
        val now = SystemClock.uptimeMillis()
        val down = wanted && !ui.link.connected
        if (ui.link.connected) gate.forget()
        downSince = if (down) downSince ?: now else null
        val downMs = now - (downSince ?: now)
        val kind = tryKind(ui, wanted, LinkService.linkRunning, downMs)
        shown = kind
        card.show(kind, gate.busy(), gate.settled(), network())
        val untilDown = (DOWN_MS - downMs).takeIf { down && kind == null && it > 0 }
        val untilFloor = gate.leftMs().takeIf { kind != null && it > 0 }
        listOfNotNull(untilDown, untilFloor).minOrNull()?.let { main.postDelayed(again, it) }
    }

    fun close() {
        main.removeCallbacks(again)
        dialog?.dismiss()
        dialog = null
    }

    private fun tap() {
        val kind = shown ?: return
        val attempt: () -> Unit =
            if (kind == TryKind.NOT_RUNNING) {
                { main.post { startOnOpen() } }
            } else {
                { controller.tryAgainNow() }
            }
        if (gate.tap(attempt) { main.post(again) }) again.run()
    }

    private fun network(): Boolean = screen.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
}
