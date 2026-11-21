// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.os.Bundle
import app.hudcompanion.R
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitAngleFan
import app.hudcompanion.shell.kit.KitAngleFanSpec
import app.hudcompanion.shell.kit.KitAngleFanTexts
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing

/**
 * Debug gallery of the settings elements of the design system (DS-FAN; `src/debug/` only; the catalog entry of the
 * Check
 * trailing, the read-only value and the angle fan until `KitCatalog` exists): a card of two choice rows (the chosen one
 * has the Check, a tap moves it), a card of a read-only value row and a value row that opens, and three angle fans in
 * cards: at 15 degrees, disabled at 15 degrees and at 0 degrees. A test finds the views in the tree. Not exported.
 */
class KitSettingsGalleryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        val style = KitStyle(this)
        val page = PageFrame(this, style, getString(R.string.kit_settings_gallery_title))
        page.addSection(getString(R.string.kit_settings_gallery_choices))
        page.addBlock(choices(style))
        page.addSection(getString(R.string.kit_settings_gallery_values))
        page.addBlock(values(style))
        page.addSection(getString(R.string.kit_settings_gallery_fan))
        page.addBlock(fanCard(style, angle = REST_ANGLE, enabled = true))
        page.addSection(getString(R.string.kit_settings_gallery_fan_disabled))
        page.addBlock(fanCard(style, angle = REST_ANGLE, enabled = false))
        page.addSection(getString(R.string.kit_settings_gallery_fan_zero))
        page.addBlock(fanCard(style, angle = 0, enabled = true))
        setContentView(page)
    }

    /** Two choices of one card; a tap moves the Check to the tapped row (radio semantics). */
    private fun choices(style: KitStyle): Card {
        val titles = listOf(R.string.kit_settings_gallery_metric, R.string.kit_settings_gallery_imperial)
        val rows =
            titles.mapIndexed { index, title ->
                ListRow(this, style, RowContent(getString(title), trailing = RowTrailing.Check(index == 0)))
            }
        rows.forEach { row -> row.setOnClickListener { rows.forEach { other -> other.checked = other === row } } }
        return Card(this, style).apply { rows.forEach { addRow(it) } }
    }

    /** A read-only value (no chevron, no listener: not a target) over a value that opens something. */
    private fun values(style: KitStyle): Card {
        val facts =
            ListRow(
                this,
                style,
                RowContent(
                    getString(R.string.kit_settings_gallery_version),
                    trailing = RowTrailing.Value(getString(R.string.kit_settings_gallery_version_value)),
                ),
            )
        val opens =
            ListRow(
                this,
                style,
                RowContent(
                    getString(R.string.kit_settings_gallery_opens),
                    trailing = RowTrailing.Value(getString(R.string.kit_settings_gallery_opens_value), chevron = true),
                ),
            ).apply { setOnClickListener { } }
        return Card(this, style).apply {
            addRow(facts)
            addRow(opens)
        }
    }

    private fun fanCard(
        style: KitStyle,
        angle: Int,
        enabled: Boolean,
    ): Card {
        val texts =
            KitAngleFanTexts(
                name = getString(R.string.kit_settings_gallery_fan_name),
                value = { getString(R.string.kit_settings_gallery_fan_value, it) },
                state = { getString(R.string.kit_settings_gallery_fan_state, it) },
                zone = getString(R.string.kit_settings_gallery_fan_zone),
            )
        val fan = KitAngleFan(this, style, KitAngleFanSpec(MIN, MAX, LABEL_STEP, A11Y_STEP, texts))
        fan.angle = angle
        fan.isEnabled = enabled
        return Card(this, style).apply { addContent(fan) }
    }

    private companion object {
        const val MIN = 0
        const val MAX = 60
        const val LABEL_STEP = 10
        const val A11Y_STEP = 5
        const val REST_ANGLE = 15
    }
}
