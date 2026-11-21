// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.view.View
import androidx.test.runner.lifecycle.Stage
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import kotlin.random.Random

/**
 * A long seeded walk of bar taps, sub-page opens and Back keys against a plain model of the navigation (one stack per
 * tab, Back to the parent, then to Home, the bar only on a tab root): after every step the page in front, the bar's
 * visibility and the selected cell must be what the model says. A failing step prints the whole walk so far.
 * Planted negative: a Back that jumps from a sub-page straight to Home -> the walk fails at the first such Back.
 */
class ShellWalkInstrumentedTest {
    private class Model {
        var tab = HOME
        var sub: PageId? = null

        val onRoot: Boolean get() = sub == null

        fun canOpen(): Boolean = onRoot && tab == SETTINGS

        fun canBack(): Boolean = !onRoot || tab != HOME
    }

    private val display = DisplayRig()
    private val rig = ShellRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    private fun title(id: Int) = rig.target.getString(id)

    private fun tap(
        tab: Int,
        model: Model,
        activity: ShellActivity,
    ): String {
        rig.tapTab(activity, tab)
        model.tab = tab
        return "tap$tab"
    }

    private fun open(
        page: PageId,
        model: Model,
        activity: ShellActivity,
    ): String {
        rig.open(activity, page)
        model.sub = page
        return "open$page"
    }

    private fun back(model: Model): String {
        rig.pressBack()
        if (model.onRoot) model.tab = HOME else model.sub = null
        return "back"
    }

    /** One random step the model allows; returns its name for the log. */
    private fun step(
        pick: Int,
        model: Model,
        random: Random,
        activity: ShellActivity,
    ): String {
        val page = if (random.nextBoolean()) PageId.LINK else PageId.GLASSES
        return when {
            pick < TAB_CHOICES && model.onRoot -> tap(pick, model, activity)
            pick == OPEN_CHOICE && model.canOpen() -> open(page, model, activity)
            pick == BACK_CHOICE && model.canBack() -> back(model)
            else -> "skip"
        }
    }

    @Test
    fun aSeededWalkOfTapsOpensAndBacksFollowsTheNavigationModel() {
        val activity = rig.show()
        val roots =
            listOf(
                rig.title(activity),
                title(R.string.app_assistant_title),
                title(R.string.app_plugins_title),
                title(R.string.app_settings_title),
            )
        val subs = mapOf(PageId.LINK to R.string.app_link_title, PageId.GLASSES to R.string.app_glasses_title)
        val random = Random(SEED)
        val model = Model()
        val log = mutableListOf<String>()
        val picks = SCRIPT + List(STEPS) { random.nextInt(CHOICES) }
        picks.forEachIndexed { n, pick ->
            log += step(pick, model, random, activity)
            val sub = model.sub
            val shown = rig.title(activity)
            val want = sub?.let { title(subs.getValue(it)) } ?: roots[model.tab]
            assertEquals("page at step $n after $log", want, shown)
            val bar = rig.onMain { rig.bar(activity).visibility }
            assertEquals("bar at step $n after $log", if (sub == null) View.VISIBLE else View.GONE, bar)
            val cells = rig.onMain { rig.bar(activity).cells.map { it.isSelected } }
            if (sub == null) assertEquals("selected at step $n after $log", model.tab, cells.indexOf(true))
        }
        assertEquals(Stage.RESUMED, rig.stage(activity))
    }

    private companion object {
        const val HOME = 0
        const val SETTINGS = 3
        const val SEED = 382L
        const val STEPS = 40

        // Settings, open, Back, Back (Home), Plugins, Settings, open, Back, Assistant, Back: each kind of step twice
        val SCRIPT = listOf(3, 4, 5, 5, 2, 3, 4, 5, 1, 5)
        const val TAB_CHOICES = 4
        const val OPEN_CHOICE = 4
        const val BACK_CHOICE = 5
        const val CHOICES = 7
    }
}
