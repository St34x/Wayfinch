// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitGlyphDrawable
import app.hudcompanion.shell.kit.KitQuickTile
import app.hudcompanion.shell.kit.KitQuickTileKind
import app.hudcompanion.shell.kit.KitQuickTileSpec
import app.hudcompanion.shell.kit.KitSlider
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.QuickRowState
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/**
 * The Home quick row (PS-21 #4b, T1.413b; `10-phone-screens.md` 7.2, UX-APP-116/123/124/125): the Brightness inline
 * [slider] and the Silent mode and Screen position tiles, in ONE row of the [plan]'s height (Brightness in the start
 * column, the two small tiles side by side in the end column) or, when [QuickRowPlan.oneColumn], one column of
 * full-width tiles. A disabled control ([quickRowReason]) is drawn at 38 %, never hidden; NO reason line below the
 * row (T1.263b r2, operator 2026-11-09: no notices on Home, the tile and the picture already say it; the 38 % and
 * TalkBack's disabled state stay). The row shows what [render] is given and sends nothing itself: the three
 * callbacks are the only way out (T1.462, wired by Home: Silent mode -> the firmware's silent frame, the level -> the
 * glasses' manual level, Screen position -> its page). The Brightness tile is the slider and nothing else (operator
 * 2026-11-15): a tap opens nothing, a drag sets the level; Auto brightness is a switch row on the Settings page.
 */
internal class QuickRow(
    context: Context,
    private val style: KitStyle,
    private val plan: QuickRowPlan,
) : LinearLayout(context) {
    var onSilent: (Boolean) -> Unit = {}
    var onLevel: (Int) -> Unit = {}
    var onPosition: () -> Unit = {}

    private val silentIcon = KitGlyph.SILENT.drawable(style)

    /** The Brightness icon: the sun, drawn solid (its only form on the tile), in the content colour. */
    private val sun = KitGlyph.BRIGHTNESS.drawable(style, style.onSurface).also { it.filled = true }
    val slider: KitSlider = KitSlider(context, style, quickSliderTexts(context), sun)
    val silent: View
    val position: View
    private var setSilent: (Boolean) -> Unit = {}

    init {
        orientation = VERTICAL
        val silentSpec = quickSilentSpec(context, silentIcon)
        val positionSpec = quickPositionSpec(context, KitGlyph.POSITION.drawable(style))
        if (plan.oneColumn) {
            silent = listTile(silentSpec, silentIcon)
            position = listTile(positionSpec, positionSpec.icon as KitGlyphDrawable)
            buildColumn()
        } else {
            silent = smallTile(silentSpec)
            position = smallTile(positionSpec)
            buildRow()
        }
        slider.onSend = { onLevel(it) }
        position.setOnClickListener { onPosition() }
    }

    /** Shows [state] and what [glasses] and the gate leave enabled: the level, Auto, Silent mode (no reason text). */
    fun render(
        state: QuickRowState,
        glasses: GlassesState,
    ) {
        val enabled = quickEnabled(quickRowReason(glasses, state.gateOpen))
        slider.level = state.level
        slider.auto = state.auto
        slider.isEnabled = enabled.brightness
        setSilent(state.paused)
        silent.isEnabled = enabled.silent
        position.isEnabled = enabled.position
    }

    private fun smallTile(spec: KitQuickTileSpec): View {
        val tile = KitQuickTile(context, style, spec)
        val icon = spec.icon as KitGlyphDrawable
        if (spec.kind == KitQuickTileKind.SWITCH) {
            tile.onChange = {
                icon.filled = it
                onSilent(it)
            }
            setSilent = {
                tile.checked = it
                icon.filled = it
            }
        }
        return tile
    }

    private fun listTile(
        spec: KitQuickTileSpec,
        icon: KitGlyphDrawable,
    ): View {
        val tile = QuickListTile(context, style, spec, icon)
        if (spec.kind == KitQuickTileKind.SWITCH) {
            tile.onChange = { onSilent(it) }
            setSilent = { tile.checked = it }
        }
        return tile
    }

    /** The two-column row: Brightness (the start column) and the end column with the two small tiles, 8 apart. */
    private fun buildRow() {
        val gap = style.px(Space.GROUP_DP)
        val row = LinearLayout(context).apply { orientation = HORIZONTAL }
        row.addView(slider, LayoutParams(0, plan.heightPx, 1f))
        val end = LinearLayout(context).apply { orientation = HORIZONTAL }
        end.addView(silent, LayoutParams(0, MATCH, 1f))
        end.addView(position, LayoutParams(0, MATCH, 1f).apply { marginStart = gap })
        row.addView(end, LayoutParams(0, plan.heightPx, 1f).apply { marginStart = gap })
        addView(row, LayoutParams(MATCH, WRAP))
    }

    /** The one-column fallback: Brightness (the slider, full width), Silent mode, Screen position, 8 apart. */
    private fun buildColumn() {
        val gap = style.px(Space.GROUP_DP)
        val line = style.spPx(Type.Phone.TITLE_LINE_SP) + 2 * style.px(Space.Phone.SM_DP)
        addView(slider, LayoutParams(MATCH, maxOf(style.px(Size.TOUCH_MIN_DP), line)))
        addView(silent, LayoutParams(MATCH, WRAP).apply { topMargin = gap })
        addView(position, LayoutParams(MATCH, WRAP).apply { topMargin = gap })
    }
}
