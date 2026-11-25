// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.hudcompanion.shell.R
import app.hudcompanion.uitokens.generated.Size

private const val CHIP_SHARE_PERCENT = 57
private const val SHARE_OF = 100

/**
 * The agent chip (design system 5.1; the operator's mockup v2 of 2026-11-15 and the chip loop of 2026-11-22): a small
 * glass pill at the right end of a 48 dp band directly above the input. It shows the picked agent in `label`, one
 * line, ellipsised so the chip is never wider than 57 % of the screen (as built), and its neighbours peeking 16 dp at
 * its sides in `muted` `caption` at 90 % (round the loop from three agents on). Exactly one of chip and strip shows: a
 * tap (finger up) hides the chip, its space kept, and opens the [KitAgentStrip] in the same band across the full chat
 * width (right edge at the pill's, the same gap mirrored at the left: the operator's amendment of 2026-11-22, R50),
 * the active name centred; a tap on any shown name picks it ([onPick]) and the chip
 * comes back with the new name; Back or a tap anywhere else brings the chip back unchanged, and that tap goes nowhere
 * else. A new agent list while open keeps the active one centred; under two agents the strip closes. TalkBack: one
 * control read `Agent, <name>, <i> of <n>` (spinner role), swipe up or down (the scroll actions) steps to the previous
 * or next agent and picks it (round the loop from three agents on), double-tap opens the names as a plain list with
 * the picked one checked, and a pick closes it. The owner adds [layer] over its content (it catches the outside tap
 * only while the strip is open) and sets [spec]; for fewer than two names the chip is gone.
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
    private val before = peek(style, Gravity.END)
    private val name = style.text(KitGeometry.AGENT_NAME_SP, KitGeometry.AGENT_NAME_LINE_SP, style.onSurface)
    private val after = peek(style, Gravity.START)
    private val back = OnBackInvokedCallback { close() }
    private val follow = ViewTreeObserver.OnGlobalLayoutListener { place() }
    private var backAt: OnBackInvokedDispatcher? = null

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
        name.ellipsize = TextUtils.TruncateAt.END
        val peekWidth = style.px(KitGeometry.AGENT_PEEK_DP)
        pill.addView(before, LinearLayout.LayoutParams(peekWidth, WRAP))
        val gap = style.px(KitGeometry.TEXT_GAP_DP)
        pill.addView(name, LinearLayout.LayoutParams(WRAP, WRAP).apply { setMargins(gap, 0, gap, 0) })
        pill.addView(after, LinearLayout.LayoutParams(peekWidth, WRAP))
        val height = style.px(KitGeometry.AGENT_PILL_DP)
        addView(pill, LayoutParams(WRAP, height, Gravity.END or Gravity.CENTER_VERTICAL))
        isFocusable = true
        // a tap (finger up) opens the strip: the chip hides then, so a finger still down never lands on a name
        setOnClickListener { if (touchExploring(context)) list() else open() }
        scrim.visibility = GONE
        scrim.setOnClickListener { close() }
        strip.onPick = ::pick
        layer.addView(scrim, LayoutParams(MATCH, MATCH))
        layer.addView(strip, LayoutParams(WRAP, WRAP))
        draw()
    }

    /** Swaps the chip for the strip in the chip's band, across the full chat width. */
    public fun open() {
        if (!KitAgentDrum.shown(spec.names.size) || strip.visibility == VISIBLE) return
        place()
        scrim.visibility = VISIBLE
        strip.show(spec.names, spec.picked, height)
        visibility = INVISIBLE // exactly one of chip and strip; the band keeps its height
        viewTreeObserver.addOnGlobalLayoutListener(follow)
        backAt = findOnBackInvokedDispatcher()
        backAt?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, back)
    }

    /** Closes the strip; the chip comes back with its name. */
    public fun close() {
        strip.hide()
        scrim.visibility = GONE
        viewTreeObserver.removeOnGlobalLayoutListener(follow)
        backAt?.unregisterOnBackInvokedCallback(back)
        backAt = null
        draw()
    }

    override fun onDetachedFromWindow() {
        close() // the strip is never restored: the page comes back with the chip
        super.onDetachedFromWindow()
    }

    /**
     * Lays the strip over the chip's band, again whenever the band moves (the keyboard opens or closes): from the
     * band's right edge to as far from the parent's left edge as the band is from its right, so it spans the chat
     * between the same margins as the input (the operator's amendment of 2026-11-22, R50: full width).
     */
    private fun place() {
        val host = IntArray(2).also(layer::getLocationInWindow)
        val band = IntArray(2).also(::getLocationInWindow)
        val start = (parent as? View)?.let { mirrored(it, band[0], width) } ?: band[0]
        val stripW = band[0] + width - start
        val offset = start - host[0]
        val top = band[1] - host[1]
        val wanted = listOf(stripW, height, offset, top)
        val at = strip.layoutParams as? LayoutParams
        val now = at?.let { listOf(it.width, it.height, it.leftMargin, it.topMargin) }
        if (now == wanted) return
        strip.layoutParams =
            LayoutParams(stripW, height).apply {
                leftMargin = offset
                topMargin = top
            }
    }

    private fun pick(index: Int) {
        close()
        if (index == spec.picked) return
        spec = spec.copy(picked = index)
        onPick(index)
    }

    /** The chip for [spec]: gone under two names, hidden (space kept) while the strip is open, else shown. */
    private fun draw() {
        val names = spec.names
        val open = strip.visibility == VISIBLE
        if (open && !KitAgentDrum.shown(names.size)) return close()
        if (open) strip.update(spec)
        visibility =
            when {
                !KitAgentDrum.shown(names.size) -> GONE
                open -> INVISIBLE
                else -> VISIBLE
            }
        before.text = neighbour(spec, -1)
        name.text = names.getOrNull(spec.picked).orEmpty()
        after.text = neighbour(spec, 1)
        val side = style.px(KitGeometry.AGENT_PILL_SIDE_DP)
        val peek = style.px(KitGeometry.AGENT_PEEK_DP)
        val gap = style.px(KitGeometry.TEXT_GAP_DP)
        val cap = resources.displayMetrics.widthPixels * CHIP_SHARE_PERCENT / SHARE_OF
        name.maxWidth = maxOf(0, cap - 2 * (side + peek + gap)) // the whole chip stays within the strip's width
        contentDescription =
            context.getString(R.string.kit_agent_chip, name.text, KitAgentDrum.position(spec), names.size)
    }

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
        val count = spec.names.size
        val earlier = KitAgentDrum.step(spec.picked, -1, count) != spec.picked
        val later = KitAgentDrum.step(spec.picked, 1, count) != spec.picked
        if (earlier) info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if (later) info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD)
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

/** The name [steps] away from the picked one (round the loop from three names on); empty where there is none. */
private fun neighbour(
    spec: KitAgentSpec,
    steps: Int,
): String {
    val at = KitAgentDrum.step(spec.picked, steps, spec.names.size)
    return if (at == spec.picked) "" else spec.names.getOrNull(at).orEmpty()
}

/**
 * The window x where the strip starts: the gap between a band ([bandLeft], [bandWidth]) and its [owner]'s right edge,
 * repeated at the owner's left edge.
 */
private fun mirrored(
    owner: View,
    bandLeft: Int,
    bandWidth: Int,
): Int {
    val ownerLeft = IntArray(2).also(owner::getLocationInWindow)[0]
    return ownerLeft + (ownerLeft + owner.width - bandLeft - bandWidth)
}

private fun peek(
    style: KitStyle,
    towards: Int,
): TextView =
    style.text(KitGeometry.AGENT_PEEK_SP, KitGeometry.AGENT_PEEK_LINE_SP, style.muted).apply {
        maxLines = 1
        setHorizontallyScrolling(true) // the far end of the name is cut by the pill's edge, as on a drum
        gravity = towards or Gravity.CENTER_VERTICAL
        alpha = KitAgentDrum.alphaPercent(1).toFloat() / SHARE_OF
    }

private fun touchExploring(context: Context): Boolean =
    context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
