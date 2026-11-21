// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import app.hudcompanion.R
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitAngleFan
import app.hudcompanion.shell.kit.KitAngleFanSpec
import app.hudcompanion.shell.kit.KitAngleFanTexts
import app.hudcompanion.shell.kit.KitButton
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitSettingRow
import app.hudcompanion.shell.kit.KitSettingRowSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.SettingBinding
import app.hudcompanion.shell.kit.SettingRowForm
import app.hudcompanion.shell.kit.SettingsSection
import app.hudcompanion.state.GlassesControls
import app.hudcompanion.state.HeadUpModel
import app.hudcompanion.uitokens.generated.Space

/**
 * The HeadUp display page (frame F3 of the settings sub-pages design, R18), opened from the Display page's `HeadUp
 * display` row: the `HeadUp Dashboard` switch card, the card of the head-up angle fan with `Reset to default`, and the
 * hint line under it. The switch and the fan show what the glasses reported ([HeadUpModel]) and are disabled until
 * they did; the fan and Reset also while the switch is reported off. Until the glasses reported an angle the fan
 * shows no value: its box keeps its place on the page but draws nothing. Every whole degree the fan hands out goes
 * to the glasses at once, Reset sends 30 degrees, a refused write puts the control back on the glasses' value, and a
 * later report of the glasses (or a write the gate let through) moves both while the page is on screen. A write the
 * gate let through shows its value until the glasses' read reply that follows it, then the read value. No
 * `Recalibrate 0° position` row: no command for it is verified on the glasses yet.
 */
internal object HeadUpPage {
    fun build(
        context: Context,
        style: KitStyle,
        back: () -> Unit,
        model: HeadUpModel = HeadUpModel(),
    ): PageFrame {
        val frame = PageFrame(context, style, context.getString(R.string.app_headup_title), back)
        frame.addSettings(listOf(SettingsSection(listOf(switchRow(context, style, model)))))
        val fan = KitAngleFan(context, style, fanSpec(context))
        val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        card.addView(fan, LinearLayout.LayoutParams(MATCH, WRAP))
        frame.addBlock(Card(context, style).apply { addContent(card) }) // the card's 16 above the fan, below Reset
        frame.addFooter(context.getString(R.string.app_headup_hint))
        var resetShown: Boolean? = null
        val show = {
            val reported = model.angle()
            reported?.let { fan.angle = it }
            fan.visibility = if (reported == null) View.INVISIBLE else View.VISIBLE // no value before the first read
            val usable = model.fanEnabled()
            fan.isEnabled = usable
            if (resetShown != usable) {
                resetShown = usable
                placeReset(card, style, usable) { model.reset() } // a passed write repaints through the listener
            }
        }
        fan.onSend = { degrees -> if (!model.send(degrees)) show() }
        show()
        follow(frame, show)
        return frame
    }

    /** The `HeadUp Dashboard` row: the kit's switch row over the glasses' head-up switch (summary On / Off). */
    private fun switchRow(
        context: Context,
        style: KitStyle,
        model: HeadUpModel,
    ): KitSettingRow<Boolean> {
        val binding = SettingBinding.live(model::switchState, model::setSwitch, GlassesControls::listen)
        val title = context.getString(R.string.app_headup_switch)
        return KitSettingRow(context, style, KitSettingRowSpec(title, binding, SettingRowForm.Toggle()))
    }

    /** The fan of the design (section 4): 0 to 60 whole degrees, a label every 10, a TalkBack swipe of 5. */
    private fun fanSpec(context: Context): KitAngleFanSpec =
        KitAngleFanSpec(
            min = 0,
            max = 60,
            labelStep = 10,
            a11yStep = 5,
            texts =
                KitAngleFanTexts(
                    name = context.getString(R.string.app_headup_angle_name),
                    value = { context.getString(R.string.app_headup_angle_value, it) },
                    state = { context.getString(R.string.app_headup_angle_state, it) },
                    zone = context.getString(R.string.app_headup_zone),
                ),
        )

    /**
     * `Reset to default` under the fan in [card] (the column inside the kit card): the kit's outlined button in a
     * container, centred, wrapping its label, 16 dp below the fan (the card's own padding is below it). The kit button
     * takes its enabled look when it is built, so a change of [enabled] builds it again in the same place.
     */
    private fun placeReset(
        card: LinearLayout,
        style: KitStyle,
        enabled: Boolean,
        onTap: () -> Unit,
    ) {
        if (card.childCount > 1) card.removeViewAt(1)
        val label = card.context.getString(R.string.app_headup_reset)
        val spec = KitButtonSpec(label, KitButtonStyle.OUTLINED, enabled = enabled, inContainer = true)
        val params = LinearLayout.LayoutParams(WRAP, WRAP)
        params.gravity = Gravity.CENTER_HORIZONTAL
        params.topMargin = style.px(Space.CARD_DP) // ui-literal-ok: F3 fan-Reset gap; the kit card has no inner gap
        card.addView(KitButton(card.context, style, KitAction(spec, onTap)), params)
    }

    /** Runs [show] each time [frame] comes on screen and after every glasses report or passed write while it is. */
    private fun follow(
        frame: View,
        show: () -> Unit,
    ) {
        frame.doOnAttach {
            show()
            val watch = GlassesControls.listen { frame.post(show) }
            frame.doOnDetach {
                watch.close()
                frame.post { follow(frame, show) } // runs on the next attach (back from a deeper page)
            }
        }
    }

    private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
}
