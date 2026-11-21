// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.os.Bundle
import app.hudcompanion.R
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitAgentChip
import app.hudcompanion.shell.kit.KitAgentSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.shell.kit.RowTrailing.Switch as RowSwitch

/**
 * Debug gallery of the component kit 1 (T1.379a; `src/debug/` only): a page frame with an app bar, a section header, a
 * card of one-line, two-line, icon, value and chevron rows, a card of switch rows and a long card, so that the page
 * scrolls on a small screen. With [EXTRA_SUB_PAGE] the app bar has a back button. Not exported.
 */
class KitGalleryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        val style = KitStyle(this)
        val back: (() -> Unit)? = if (intent.getBooleanExtra(EXTRA_SUB_PAGE, false)) ({ finish() }) else null
        val page = PageFrame(this, style, getString(R.string.kit_gallery_title), back)
        page.addSection(getString(R.string.kit_gallery_rows))
        page.addBlock(
            Card(this, style).apply {
                addRow(ListRow(this@KitGalleryActivity, style, RowContent(getString(R.string.kit_gallery_one_line))))
                addRow(
                    row(
                        style,
                        RowContent(
                            getString(R.string.kit_gallery_value),
                            trailing = RowTrailing.Value("On", chevron = true),
                        ),
                    ),
                )
                addRow(
                    row(
                        style,
                        RowContent(
                            getString(R.string.kit_gallery_two_lines),
                            getString(R.string.kit_gallery_summary),
                            trailing = RowTrailing.Chevron,
                        ),
                    ),
                )
                addRow(
                    row(
                        style,
                        RowContent(
                            getString(R.string.kit_gallery_icon),
                            icon = getDrawable(android.R.drawable.ic_menu_info_details),
                        ),
                    ),
                )
            },
        )
        page.addSection(getString(R.string.kit_gallery_switches))
        page.addBlock(
            Card(this, style).apply {
                addRow(switchRow(style, getString(R.string.kit_gallery_switch_a), on = false))
                addRow(switchRow(style, getString(R.string.kit_gallery_switch_b), on = true))
            },
        )
        page.addSection(getString(R.string.kit_gallery_more))
        page.addBlock(
            Card(this, style).apply {
                repeat(MORE_ROWS) {
                    val title = getString(R.string.kit_gallery_more_row, it + 1)
                    addRow(row(style, RowContent(title, trailing = RowTrailing.Chevron)))
                }
            },
        )
        agentChip(page, style)
        setContentView(page)
    }

    /** Design system 5.1: the agent chip, collapsed, the middle one of three names picked. */
    private fun agentChip(
        page: PageFrame,
        style: KitStyle,
    ) {
        page.addSection(getString(R.string.kit_gallery_agent_chip))
        val names = getString(R.string.kit_gallery_agent_names).split(',')
        page.addBlock(KitAgentChip(this, style).apply { spec = KitAgentSpec(names, 1) })
    }

    private fun switchRow(
        style: KitStyle,
        title: String,
        on: Boolean,
    ): ListRow = ListRow(this, style, RowContent(title, trailing = RowSwitch(checked = on)))

    private fun row(
        style: KitStyle,
        content: RowContent,
    ): ListRow = ListRow(this, style, content).apply { setOnClickListener { } }

    companion object {
        const val EXTRA_SUB_PAGE = "sub_page"
        private const val MORE_ROWS = 6
    }
}
