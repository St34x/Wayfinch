// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.View
import android.view.ViewTreeObserver
import app.hudcompanion.R
import app.hudcompanion.glasses.text.link.LinkHint
import app.hudcompanion.service.GlassesController
import app.hudcompanion.service.GlassesFactsReader
import app.hudcompanion.service.GlassesOwner
import app.hudcompanion.service.LinkBattery
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitSheetSpec
import app.hudcompanion.shell.kit.KitSnackbarHost
import app.hudcompanion.shell.kit.KitSnackbarResult
import app.hudcompanion.shell.kit.KitSnackbarSpec
import app.hudcompanion.shell.kit.KitSnackbarState
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.state.batteryPill
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * PS-42 Settings > Glasses, a sub-page (back button, no bottom bar; T1.386a). The real pairing state from the
 * process's one [GlassesController] ([GlassesOwner]), one primary action per state, and the Forget card only with a
 * stored pin: it opens PS-51, and nothing is forgotten until Forget in the sheet is tapped. The page watches the
 * controller while it is on screen and again when the window regains focus (the Bluetooth switch or a permission may
 * have changed meanwhile).
 */
internal object GlassesPage {
    fun build(
        context: Context,
        style: KitStyle,
        onBack: () -> Unit,
    ): PageFrame {
        val frame = PageFrame(context, style, context.getString(R.string.app_glasses_title), onBack)
        GlassesPageHost(frame, style, GlassesOwner.controller(context))
        return frame
    }
}

/** Binds the page's [frame] to [glasses]: renders on every change while attached, runs the actions and the sheet. */
private class GlassesPageHost(
    private val frame: PageFrame,
    private val style: KitStyle,
    private val glasses: GlassesController,
) {
    private val context = frame.context
    private val views = GlassesPageViews(context, style)
    private val forget = ForgetFlow(glasses)
    private val snackbar = KitSnackbarState()
    private var scope: CoroutineScope? = null
    private var sheet: KitSheet? = null
    private var wasLow = false
    private val focus = ViewTreeObserver.OnWindowFocusChangeListener { if (it) render() }

    init {
        frame.addBlock(views.content)
        frame.setSnackbarHost(KitSnackbarHost(context, style, snackbar))
        frame.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = start()

                override fun onViewDetachedFromWindow(v: View) = stop()
            },
        )
        render()
    }

    private fun start() {
        val watching = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = watching
        watching.launch { glasses.state.collect { render() } }
        watching.launch {
            glasses.hint.collect {
                // T1.450: one plain line when the Even app seems to hold the glasses, or none are paired (B-03)
                val text =
                    when (it) {
                        LinkHint.CLOSE_VENDOR_APP -> R.string.app_glasses_close_vendor_app
                        LinkHint.PAIR_FIRST -> R.string.app_glasses_pair_first
                        null -> null
                    }
                if (text != null) {
                    snackbar.show(KitSnackbarSpec(context.getString(text)))
                }
            }
        }
        frame.viewTreeObserver.addOnWindowFocusChangeListener(focus)
    }

    private fun stop() {
        scope?.cancel()
        scope = null
        frame.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
        sheet?.dismiss()
        sheet = null
        forget.cancel()
    }

    private fun render() {
        val battery = batteryPill(LinkBattery.reading.g2, charging = false, wasLow = wasLow)
        wasLow = lowMarkAfter(wasLow, battery)
        val facts = GlassesFactsReader.read(context, glasses, battery)
        views.render(glassesPageModel(facts, forget.failed), ::act, ::askForget)
    }

    /** The page's action; a Connect also asks once for the battery-optimisation exemption (T1.450). */
    private fun act(action: GlassesAction) {
        action.perform(glasses)
        val connects = action == GlassesAction.CONNECT || action == GlassesAction.PAIR
        if (connects && sheet == null && BatteryAsk.shouldAsk(context)) askBattery()
    }

    private fun askBattery() {
        BatteryAsk.markAsked(context)
        val spec =
            KitSheetSpec(
                title = context.getString(R.string.app_glasses_title),
                body = context.getString(R.string.app_glasses_battery_reason),
                dismiss = KitAction(KitButtonSpec(context.getString(R.string.app_dialog_cancel))) { closeSheet() },
                confirm =
                    KitAction(KitButtonSpec(context.getString(R.string.app_glasses_battery_ok))) {
                        closeSheet()
                        BatteryAsk.open(context)
                    },
            )
        sheet = KitSheet(context, style, spec).also { it.show() }
    }

    /** PS-51: opens the sheet; Cancel, Back and a tap outside change nothing (UX-DEV-31). */
    private fun askForget() {
        forget.ask()
        val spec =
            KitSheetSpec(
                title = context.getString(R.string.app_dialog_forget_title),
                body = context.getString(R.string.app_dialog_forget_body),
                dismiss = KitAction(KitButtonSpec(context.getString(R.string.app_dialog_cancel))) { closeSheet() },
                confirm = KitAction(forgetSpec()) { confirmForget() },
            )
        sheet = KitSheet(context, style, spec).also { it.show() }
    }

    private fun forgetSpec() = KitButtonSpec(context.getString(R.string.app_dialog_forget), KitButtonStyle.DESTRUCTIVE)

    private fun closeSheet() {
        forget.cancel()
        sheet?.dismiss()
        sheet = null
    }

    /** Forget in the sheet (UX-DEV-32, 33): "No glasses paired" and the snackbar, or the failure line. */
    private fun confirmForget() {
        sheet?.dismiss()
        sheet = null
        val done = forget.confirm()
        render()
        if (!done) return
        val spec =
            KitSnackbarSpec(
                context.getString(R.string.app_glasses_forgotten),
                context.getString(R.string.app_glasses_bluetooth_settings),
            )
        snackbar.show(spec) { if (it == KitSnackbarResult.ACTION) openBluetoothSettings() }
    }

    private fun openBluetoothSettings() {
        try {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            // a phone without the screen: the snackbar action does nothing
        }
    }
}
