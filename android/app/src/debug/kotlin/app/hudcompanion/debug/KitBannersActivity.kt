// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.os.Bundle
import app.hudcompanion.R
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitActionBanner
import app.hudcompanion.shell.kit.KitActionPair
import app.hudcompanion.shell.kit.KitBannerSpec
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitRowBanner
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitSheetChoices
import app.hudcompanion.shell.kit.KitSheetSpec
import app.hudcompanion.shell.kit.KitSnackbarHost
import app.hudcompanion.shell.kit.KitSnackbarResult
import app.hudcompanion.shell.kit.KitSnackbarSpec
import app.hudcompanion.shell.kit.KitSnackbarState
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame

/**
 * Debug gallery of the component kit 2, round 2 (T1.379b; `src/debug/` only): a row banner, a critical row banner, an
 * action banner with a short and one with a long body, and a snackbar host and a bottom sheet that a test opens with
 * [showSnackbar], [showSheet] and [showChoices]. [taps] counts what the controls did. Not exported.
 */
class KitBannersActivity : Activity() {
    lateinit var page: PageFrame
        private set
    lateinit var style: KitStyle
        private set
    val snackbar = KitSnackbarState()
    var sheet: KitSheet? = null
        private set
    val taps = mutableListOf<String>()
    var snackbarEnd: KitSnackbarResult? = null
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        style = KitStyle(this)
        page = PageFrame(this, style, getString(R.string.kit_banners_title))
        page.addSection(getString(R.string.kit_banners_row))
        page.addBlock(KitRowBanner(this, style, spec(critical = false), { taps += "row" }))
        page.addBlock(KitRowBanner(this, style, spec(critical = true), { taps += "critical" }))
        page.addSection(getString(R.string.kit_banners_action))
        page.addBlock(actionBanner(R.string.kit_banners_body_short))
        page.addBlock(actionBanner(R.string.kit_banners_body_long))
        page.setSnackbarHost(KitSnackbarHost(this, style, snackbar))
        setContentView(page)
    }

    private fun spec(critical: Boolean) =
        KitBannerSpec(
            checkNotNull(getDrawable(android.R.drawable.ic_dialog_info)),
            getString(R.string.kit_banners_title_text),
            getString(R.string.kit_banners_body_short),
            critical,
        )

    private fun action(
        label: Int,
        look: KitButtonStyle,
    ) = KitAction(KitButtonSpec(getString(label), look)) { taps += getString(label) }

    private fun actionBanner(body: Int) =
        KitActionBanner(
            this,
            style,
            spec(critical = false).copy(body = getString(body)),
            KitActionPair(
                action(R.string.kit_banners_later, KitButtonStyle.TEXT),
                action(R.string.kit_banners_enrol, KitButtonStyle.FILLED),
            ),
        )

    /** Shows the snackbar with an action; how it ended is in [snackbarEnd]. */
    fun showSnackbar() {
        snackbarEnd = null
        val spec = KitSnackbarSpec(getString(R.string.kit_banners_snack), getString(R.string.kit_banners_undo))
        snackbar.show(spec) { snackbarEnd = it }
    }

    /**
     * Opens the confirm sheet (the long PS-51 body when [longBody]; Forget alone when [oneButton]; on the safe palette
     * when [safe]); Cancel, Back and a tap on the dimmed page note "Cancel", Forget notes "Forget".
     */
    fun showSheet(
        longBody: Boolean = false,
        safe: Boolean = false,
        oneButton: Boolean = false,
        bodyRepeats: Int = 1,
    ) {
        val forget = action(R.string.kit_banners_forget, KitButtonStyle.DESTRUCTIVE)
        val body = if (longBody) R.string.kit_banners_dialog_body_long else R.string.kit_banners_dialog_body
        val spec =
            KitSheetSpec(
                title = getString(R.string.kit_banners_dialog_title),
                body = List(bodyRepeats) { getString(body) }.joinToString(" "),
                confirm = KitAction(forget.spec.copy(onSafeSurface = safe), forget.onClick),
                dismiss = if (oneButton) null else action(R.string.kit_banners_cancel, KitButtonStyle.TEXT),
            )
        sheet = KitSheet(this, style, spec).also { it.show() }
    }

    /** Opens the choice sheet with row [selected] chosen; a pick notes "pick <index>". */
    fun showChoices(selected: Int? = 1) {
        val labels =
            listOf(R.string.kit_banners_choice_3, R.string.kit_banners_choice_5, R.string.kit_banners_choice_10)
                .map { getString(it) }
        val choices = KitSheetChoices(labels, selected) { taps += "pick $it" }
        val spec = KitSheetSpec(title = getString(R.string.kit_banners_choice_title), choices = choices)
        sheet = KitSheet(this, style, spec).also { it.show() }
    }
}
