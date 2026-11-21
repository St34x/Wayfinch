// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.state.GlassesControls
import app.hudcompanion.ui.home.stepSlider
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type

/**
 * The Screen position page (T1.462; frame 7 of the team's 2026-11-05 target mockups, PD-09), opened by the Home
 * Position tile: the caption \"Changes show on the glasses right away.\", then Distance (3 stops Near / Medium / Far =
 * the firmware's 0 / 1 / 2) and Height (0..12, 13 stops), each a card with its name, its value and the slider. Every
 * stop the user moves to goes to the glasses at once (the height frame, then the distance frame, through the gate); a
 * refused write puts the slider back on the glasses' value. The sliders show what the glasses reported and are
 * disabled until they did (no link, or no read reply yet). Head-up tilt and `Reset to default` are not built (not
 * ordered; no default height or distance in the spec).
 */
internal object PositionPage {
    private const val HEIGHT_MAX = 12
    private const val DISTANCE_MAX = 2

    fun build(
        context: Context,
        style: KitStyle,
        back: () -> Unit,
    ): View {
        val frame = PageFrame(context, style, context.getString(R.string.app_position_title), back)
        val caption = style.text(Type.Phone.LABEL_SP, Type.Phone.LABEL_LINE_SP, style.muted)
        caption.text = context.getString(R.string.app_settings_apply_live)
        frame.addBlock(caption)
        val words = listOf(R.string.app_position_near, R.string.app_position_medium, R.string.app_position_far)
        val distance = Group(context, style, R.string.app_position_distance, 0..DISTANCE_MAX)
        distance.valueOf = { context.getString(words[it]) }
        distance.labels(style, words.map(context::getString))
        val height = Group(context, style, R.string.app_position_height, 0..HEIGHT_MAX)
        height.valueOf = { context.getString(R.string.app_position_value, it) }
        height.labels(
            style,
            listOf(
                context.getString(R.string.app_position_lower, 0),
                context.getString(R.string.app_position_higher, HEIGHT_MAX),
            ),
        )
        frame.addBlock(distance.card)
        frame.addBlock(height.card)
        val show = {
            val now = GlassesControls.state
            distance.show(now.distance)
            height.show(now.height)
        }
        val send = {
            if (!GlassesControls.setPosition(height.slider.progress, distance.slider.progress)) show()
        }
        distance.onStop = send
        height.onStop = send
        show()
        val watch = arrayOfNulls<AutoCloseable>(1)
        frame.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    show()
                    watch[0] = GlassesControls.listen { frame.post(show) }
                }

                override fun onViewDetachedFromWindow(v: View) {
                    watch[0]?.close()
                }
            },
        )
        return frame
    }

    /** The end labels of the group, spread from start to end (3 for Distance: start, centre, end; 2 for Height). */
    private fun Group.labels(
        style: KitStyle,
        texts: List<String>,
    ) {
        texts.forEachIndexed { index, text ->
            val label = style.text(Type.Phone.LABEL_SP, Type.Phone.LABEL_LINE_SP, style.muted)
            label.text = text
            label.gravity =
                when (index) {
                    0 -> Gravity.START
                    texts.lastIndex -> Gravity.END
                    else -> Gravity.CENTER_HORIZONTAL
                }
            ends.addView(label, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
    }

    /** One card of the page: name and value, the slider over [range], the end labels under it. */
    private class Group(
        context: Context,
        private val style: KitStyle,
        name: Int,
        range: IntRange,
    ) {
        val card = Card(context, style)
        val slider: SeekBar = stepSlider(context, style, range, ticks = true)
        private val value: TextView = style.text(Type.Phone.BODY_SP, Type.Phone.BODY_LINE_SP, style.onSurface)
        val ends = LinearLayout(context)
        var onStop: () -> Unit = {}
        var valueOf: (Int) -> String = { "" }

        init {
            val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            val title = style.text(Type.Phone.BODY_SP, Type.Phone.BODY_LINE_SP, style.onSurface)
            title.text = context.getString(name)
            head.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f))
            head.addView(value, LinearLayout.LayoutParams(WRAP, WRAP))
            val pad = style.px(Space.Phone.M_DP)
            card.addView(head, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = pad })
            val near = style.px(Space.Phone.S_DP)
            card.addView(slider, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = near })
            card.addView(ends, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = pad })
            slider.setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(
                        bar: SeekBar,
                        progress: Int,
                        fromUser: Boolean,
                    ) {
                        value.text = valueOf(progress)
                        if (fromUser) onStop()
                    }

                    override fun onStartTrackingTouch(bar: SeekBar) = Unit

                    override fun onStopTrackingTouch(bar: SeekBar) = Unit
                },
            )
        }

        /** The glasses' [reported] value, or disabled (38 %) while none is known. */
        fun show(reported: Int?) {
            slider.isEnabled = reported != null
            card.alpha = if (reported != null) 1f else DISABLED_ALPHA
            if (reported != null) slider.progress = reported
            value.text = reported?.let(valueOf).orEmpty()
        }
    }

    private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    private const val DISABLED_ALPHA = 0.38f
}
