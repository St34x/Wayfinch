// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.os.Bundle
import app.hudcompanion.R
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitButton
import app.hudcompanion.shell.kit.KitButtonPair
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame

/**
 * Debug gallery of the component kit 2, round 1 (T1.379b; `src/debug/` only): the four button styles, a disabled and a
 * long-label button, two buttons side by side, a field at rest, filled and in error. The page is a [PageFrame]; a test
 * adds the action area and the progress bar to it (see `KitFormsInstrumentedTest`). Not exported.
 */
class KitFormsActivity : Activity() {
    lateinit var page: PageFrame
        private set
    lateinit var style: KitStyle
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        style = KitStyle(this)
        page = PageFrame(this, style, getString(R.string.kit_forms_title))
        page.addSection(getString(R.string.kit_forms_buttons))
        addButton(R.string.kit_forms_filled, KitButtonStyle.FILLED)
        addButton(R.string.kit_forms_outlined, KitButtonStyle.OUTLINED)
        addButton(R.string.kit_forms_text, KitButtonStyle.TEXT)
        addButton(R.string.kit_forms_destructive, KitButtonStyle.DESTRUCTIVE)
        addButton(R.string.kit_forms_disabled, KitButtonStyle.FILLED, enabled = false)
        addButton(R.string.kit_forms_long, KitButtonStyle.OUTLINED)
        val cancel = action(R.string.kit_forms_cancel, KitButtonStyle.OUTLINED)
        page.addBlock(KitButtonPair(this, style, cancel, action(R.string.kit_forms_continue, KitButtonStyle.FILLED)))
        page.addSection(getString(R.string.kit_forms_fields))
        addField(R.string.kit_forms_field_empty, value = null, error = null)
        addField(R.string.kit_forms_field_filled, R.string.kit_forms_value, error = null)
        addField(R.string.kit_forms_field_error, R.string.kit_forms_value, R.string.kit_forms_error)
        setContentView(page)
    }

    private fun action(
        label: Int,
        look: KitButtonStyle,
        enabled: Boolean = true,
    ) = KitAction(KitButtonSpec(getString(label), look, enabled)) {}

    private fun addButton(
        label: Int,
        look: KitButtonStyle,
        enabled: Boolean = true,
    ) = page.addBlock(KitButton(this, style, action(label, look, enabled)))

    private fun addField(
        label: Int,
        value: Int?,
        error: Int?,
    ) = page.addBlock(
        KitField(this, style, getString(label)).also { field ->
            value?.let { field.value = getString(it) }
            error?.let { field.error = getString(it) }
        },
    )
}
