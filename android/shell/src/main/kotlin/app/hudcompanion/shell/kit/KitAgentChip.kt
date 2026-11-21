// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import app.hudcompanion.shell.R
import app.hudcompanion.uitokens.generated.Size

private const val STRIP_SHARE_PERCENT = 57
private const val SHARE_OF = 100

/**
 * The agent chip (design system 5.1; the operator's mockup v2 of 2026-11-15): a small glass pill at the right end of a
 * 48 dp band directly above the input. It shows the picked agent in `label` and its neighbours peeking 16 dp at its
 * sides in `muted` `caption` at 90 % (the hint of the drum). Touching it opens the [KitAgentStrip] upward over the
 * list, right-aligned to the pill, 57 % of the screen wide, its bottom 4 dp above the band; until a tap picks a name
 * the chip keeps the old one. A tap on the highlighted name picks it ([onPick]), the strip collapses into the chip; a
 * tap anywhere else closes it unchanged. TalkBack: one control read `Agent, <name>, <i> of <n>` (spinner role), swipe
 * up or down (the scroll actions) steps to the previous or next agent and picks it, double-tap opens the names as a
 * plain list with the picked one checked, and a pick closes it. The owner adds [layer] over its content (it catches
 * the outside tap only while the strip is open) and sets [spec]; for fewer than two names the chip is gone.
 */
public class KitAgentChip(
    context: Context,
    private val style: KitStyle,
) : FrameLayout(context) {
    /** The index of the agent he picked (strip tap, TalkBack step or list). */
    public var onPick: (Int) -> Unit = {}

    /** The overlay the owner lays over its whole content: the open strip and the outside-tap catcher. */
    public val layer: FrameLayout = FrameLayout(context)

    /** The open state, placed in [layer]. */
    public val strip: KitAgentStrip = KitAgentStrip(context, style)

    private val scrim = View(context)
    private val pill = LinearLayout(context)
    private val before = peek(Gravity.END)
    private val name = style.text(KitGeometry.AGENT_NAME_SP, KitGeometry.AGENT_NAME_LINE_SP, style.onSurface)
    private val after = peek(Gravity.START)

    /** The names and the picked one; set by the owner on every change. */
    public var spec: KitAgentSpec = KitAgentSpec(emptyList(), 0)
        set(value) {
            field = value
            draw()
        }

    init {
        minimumHeight = style.px(Size.Phone.TOUCH_MIN_DP)
        pill.gravity = Gravity.CENTER_VERTICAL
        pill.background = agentGlass(style)
        val side = style.px(KitGeometry.AGENT_PILL_SIDE_DP)
        pill.setPadding(side, 0, side, 0)
        pill.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        name.maxLines = 1
        val peekWidth = style.px(KitGeometry.AGENT_PEEK_DP)
        pill.addView(before, LinearLayout.LayoutParams(peekWidth, WRAP))
        val gap = style.px(KitGeometry.TEXT_GAP_DP)
        pill.addView(name, LinearLayout.LayoutParams(WRAP, WRAP).apply { setMargins(gap, 0, gap, 0) })
        pill.addView(after, LinearLayout.LayoutParams(peekWidth, WRAP))
        val height = style.px(KitGeometry.AGENT_PILL_DP)
        addView(pill, LayoutParams(WRAP, height, Gravity.END or Gravity.CENTER_VERTICAL))
        isFocusable = true
        setOnTouchListener { _, event ->
            // a finger down on the chip opens the strip (mockup frame a); the touch goes on to the click as usual
            if (event.actionMasked == MotionEvent.ACTION_DOWN && !touchExploring()) open()
            false
        }
        setOnClickListener { if (touchExploring()) list() }
        scrim.visibility = GONE
        scrim.setOnClickListener { close() }
        strip.onPick = ::pick
        layer.addView(scrim, LayoutParams(MATCH, MATCH))
        layer.addView(strip, LayoutParams(WRAP, WRAP))
        draw()
    }

    /** Opens the strip over the list: right edge at the pill's, 57 % wide, its bottom 4 dp above the band. */
    public fun open() {
        if (!KitAgentDrum.shown(spec.names.size) || strip.visibility == VISIBLE) return
        val host = IntArray(2).also(layer::getLocationInWindow)
        val band = IntArray(2).also(::getLocationInWindow)
        val at = IntArray(2).also(pill::getLocationInWindow)
        val width = resources.displayMetrics.widthPixels * STRIP_SHARE_PERCENT / SHARE_OF
        val height = style.px(Size.Phone.TOUCH_MIN_DP)
        val right = at[0] - host[0] + pill.width
        strip.layoutParams =
            LayoutParams(width, height).apply {
                leftMargin = right - width
                topMargin = band[1] - host[1] - style.px(KitGeometry.AGENT_STRIP_GAP_DP) - height
            }
        scrim.visibility = VISIBLE
        strip.show(spec.names, spec.picked, width - pill.width / 2)
    }

    /** Closes the strip; the chip keeps its name. */
    public fun close() {
        strip.visibility = GONE
        scrim.visibility = GONE
    }

    private fun pick(index: Int) {
        close()
        if (index == spec.picked) return
        spec = spec.copy(picked = index)
        onPick(index)
    }

    private fun draw() {
        val names = spec.names
        visibility = if (KitAgentDrum.shown(names.size)) VISIBLE else GONE
        before.text = names.getOrNull(spec.picked - 1).orEmpty()
        name.text = names.getOrNull(spec.picked).orEmpty()
        after.text = names.getOrNull(spec.picked + 1).orEmpty()
        contentDescription =
            context.getString(R.string.kit_agent_chip, name.text, KitAgentDrum.position(spec), names.size)
    }

    private fun peek(towards: Int): TextView =
        style.text(KitGeometry.AGENT_PEEK_SP, KitGeometry.AGENT_PEEK_LINE_SP, style.muted).apply {
            maxLines = 1
            setHorizontallyScrolling(true) // the far end of the name is cut by the pill's edge, as on a drum
            gravity = towards or Gravity.CENTER_VERTICAL
            alpha = KitAgentDrum.alphaPercent(1).toFloat() / SHARE_OF
        }

    private fun touchExploring(): Boolean =
        context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

    /** TalkBack's way in: the names as a plain list, the picked one checked; a pick closes it. */
    private fun list() {
        val names = spec.names.toTypedArray()
        val builder = AlertDialog.Builder(context)
        builder.setSingleChoiceItems(names, spec.picked) { dialog, which ->
            dialog.dismiss()
            pick(which)
        }
        builder.show()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Spinner::class.java.name
        if (spec.picked > 0) info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if (spec.picked < spec.names.size - 1) info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD)
    }

    override fun performAccessibilityAction(
        action: Int,
        arguments: Bundle?,
    ): Boolean =
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> stepped(1)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> stepped(-1)
            else -> super.performAccessibilityAction(action, arguments)
        }

    private fun stepped(steps: Int): Boolean {
        val to = KitAgentDrum.step(spec.picked, steps, spec.names.size)
        if (to == spec.picked) return false
        pick(to)
        announceForAccessibility(contentDescription)
        return true
    }
}
