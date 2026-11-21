// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type

/** A snackbar's text and its one optional action word. */
public data class KitSnackbarSpec(
    val message: CharSequence,
    val actionLabel: CharSequence? = null,
)

/** How a snackbar ended. */
public enum class KitSnackbarResult {
    /** The action was tapped. */
    ACTION,

    /** [KitSnackbarState.dismiss] was called, or a newer snackbar replaced it. */
    DISMISSED,

    /** The 6 s (`motion.phone.snackbar`) passed. */
    TIMED_OUT,
}

/**
 * What the screen shows as its snackbar. [show] puts [KitSnackbarSpec] on screen for 6 s (`KitGeometry.SNACKBAR_MS`)
 * unless it is acted on, dismissed or replaced, and tells how it ended. [timer] runs a task after a delay and returns
 * the function that cancels it (a test passes its own clock; the default is the main looper). Call it on the main
 * thread.
 */
public class KitSnackbarState(
    private val timer: (Long, Runnable) -> () -> Unit = ::mainTimer,
) {
    /** The snackbar on screen now, or null. */
    public var current: KitSnackbarSpec? = null
        private set

    /** Called with the new [current] after every change. */
    public var onChange: ((KitSnackbarSpec?) -> Unit)? = null

    private var ended: ((KitSnackbarResult) -> Unit)? = null
    private var cancelTimer: (() -> Unit)? = null
    private var generation = 0

    /** Shows [spec], replacing a snackbar already on screen (which ends as dismissed); [onEnd] hears how it ended. */
    public fun show(
        spec: KitSnackbarSpec,
        onEnd: (KitSnackbarResult) -> Unit = {},
    ) {
        finish(KitSnackbarResult.DISMISSED, notify = false)
        current = spec
        ended = onEnd
        generation += 1
        val mine = generation
        val task = Runnable { if (mine == generation) finish(KitSnackbarResult.TIMED_OUT) }
        cancelTimer = timer(KitGeometry.SNACKBAR_MS.toLong(), task)
        onChange?.invoke(spec)
    }

    /** The action was tapped. */
    public fun action() {
        finish(KitSnackbarResult.ACTION)
    }

    /** Ends the snackbar on screen, if any. */
    public fun dismiss() {
        finish(KitSnackbarResult.DISMISSED)
    }

    private fun finish(
        result: KitSnackbarResult,
        notify: Boolean = true,
    ) {
        val done = ended ?: return
        cancelTimer?.invoke()
        cancelTimer = null
        ended = null
        current = null
        if (notify) onChange?.invoke(null)
        done(result)
    }
}

internal fun mainTimer(
    millis: Long,
    task: Runnable,
): () -> Unit {
    val handler = Handler(Looper.getMainLooper())
    handler.postDelayed(task, millis)
    return { handler.removeCallbacks(task) }
}

/**
 * The snackbar (PS §2): `on_surface` fill with `surface` text, radius 12, at least 48 dp high, the message and one
 * action word as a button of at least 48 x 48 dp. A polite live region, so TalkBack reads the message when it
 * appears. The action calls [onAction].
 */
public class KitSnackbar(
    context: Context,
    style: KitStyle,
    spec: KitSnackbarSpec,
    onAction: () -> Unit,
) : LinearLayout(context) {
    public val messageView: TextView = style.text(Type.Phone.LABEL_SP, Type.Phone.LABEL_LINE_SP, style.surface)
    public val actionView: Button? = spec.actionLabel?.let { actionButton(context, style, it, onAction) }

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = style.px(KitGeometry.SNACKBAR_MIN_DP)
        background =
            GradientDrawable().apply {
                setColor(style.onSurface)
                cornerRadius = style.px(KitGeometry.BANNER_RADIUS_DP).toFloat()
            }
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        messageView.text = spec.message
        val side = style.px(KitGeometry.CARD_PADDING_DP)
        val above = style.px(Space.Phone.SM_DP)
        messageView.setPadding(side, above, 0, above)
        addView(messageView, LayoutParams(0, WRAP, 1f))
        actionView?.let { addView(it, LayoutParams(WRAP, WRAP)) }
    }

    private companion object {
        fun actionButton(
            context: Context,
            style: KitStyle,
            label: CharSequence,
            onAction: () -> Unit,
        ): Button =
            Button(context, null, 0).apply {
                style.format(this, Type.Phone.LABEL_SP, Type.Phone.LABEL_LINE_SP, style.surface)
                typeface = Typeface.create(Typeface.DEFAULT, MEDIUM_WEIGHT, false)
                isAllCaps = false
                gravity = Gravity.CENTER
                text = label
                minHeight = style.px(KitGeometry.SNACKBAR_MIN_DP)
                minWidth = style.px(KitGeometry.SNACKBAR_MIN_DP)
                val side = style.px(KitGeometry.CARD_PADDING_DP)
                setPadding(side, 0, side, 0)
                background = style.ripple()
                setOnClickListener { onAction() }
            }
    }
}

/**
 * Where the screen shows its snackbar: a strip of the width of the screen between two 16 dp margins, empty (0 dp high)
 * while nothing shows, with the [KitSnackbar] 8 dp above its bottom edge while [state] has one.
 * [PageFrame.setSnackbarHost]
 * puts it above the bottom bar or the action area.
 */
public class KitSnackbarHost(
    context: Context,
    private val style: KitStyle,
    private val state: KitSnackbarState,
) : FrameLayout(context) {
    init {
        state.onChange = { render(it) }
        render(state.current)
    }

    private fun render(spec: KitSnackbarSpec?) {
        removeAllViews()
        spec ?: return
        val params = LayoutParams(MATCH, WRAP)
        val margin = style.px(KitGeometry.SCREEN_MARGIN_DP)
        params.setMargins(margin, 0, margin, style.px(KitGeometry.BUTTON_GAP_DP))
        addView(KitSnackbar(context, style, spec) { state.action() }, params)
    }
}
