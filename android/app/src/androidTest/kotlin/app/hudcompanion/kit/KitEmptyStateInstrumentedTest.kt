// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitEmptySpec
import app.hudcompanion.shell.kit.KitEmptyState
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * The one empty state on the device: a heading and a grey line and nothing else (no picture, no button), centred, in
 * the colours of the kit, with a button only when the spec carries an action. The screenshots (`T1380SHOT` lines in
 * logcat) are the Assistant and To-do pages at 412 x 915 font 100 % (light and dark) and 360 x 640 font 200 %.
 */
class KitEmptyStateInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val pages = KitPages(rig)
    private val harness = ScreenConformance()
    private val nightBefore = display.shell("cmd uimode night").trim()

    private val assistant = KitEmptySpec("Ask on your glasses or type here", "Answers stay on this phone.")
    private val todo = KitEmptySpec("Nothing to do", "Add an item in the field above.")

    private fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun show(
        viewport: Viewport,
        pageTitle: String,
        spec: KitEmptySpec,
    ): Pair<KitStyle, KitEmptyState> {
        val (activity, page) =
            pages.show(viewport) { a, s ->
                PageFrame(a, s, pageTitle).apply { addBlock(KitEmptyState(a, s, spec)) }
            }
        return KitStyle(activity) to page.all<KitEmptyState>().single()
    }

    @Test
    fun anEmptyStateIsAHeadingAndAGreyLineAndNothingElse() {
        val (style, state) = show(Viewport.REFERENCE, "Assistant", assistant)
        assertEquals(2, state.childCount)
        val (heading, line) = state.all<TextView>().let { it[0] to it[1] }
        assertEquals("Ask on your glasses or type here", heading.text.toString())
        assertEquals("Answers stay on this phone.", line.text.toString())
        assertEquals(style.onSurface, heading.currentTextColor)
        assertEquals(style.muted, line.currentTextColor)
        assertEquals(style.spPx(22).toFloat(), heading.textSize, 0.5f)
        assertEquals(style.spPx(16).toFloat(), line.textSize, 0.5f)
        assertTrue("no picture", state.all<ImageView>().isEmpty())
        assertTrue("no button", state.all<Button>().isEmpty())
    }

    @Test
    fun bothLinesAreCentredOnTheScreenAndWrapAtTheSmallestWindow() {
        listOf(Viewport.REFERENCE, Viewport.SMALL_200).forEach { viewport ->
            val (_, state) = show(viewport, "To-do", todo)
            state.all<TextView>().forEach {
                val middle = it.boundsDp().centerX()
                assertEquals("${it.text} centred at ${viewport.label}", viewport.widthDp / 2f, middle, 1f)
                assertTrue("${it.text} stays inside the window", it.boundsDp().right <= viewport.widthDp - 16f + 0.5f)
            }
        }
    }

    @Test
    fun thereAre32dpOfRoomAboveAndBelowAndEightBetweenTheTwoLines() {
        val (_, state) = show(Viewport.REFERENCE, "To-do", todo)
        val d = state.resources.displayMetrics.density
        assertEquals(32f, state.paddingTop / d, 0.5f)
        assertEquals(32f, state.paddingBottom / d, 0.5f)
        val (heading, line) = state.all<TextView>().let { it[0] to it[1] }
        assertEquals(8f, line.boundsDp().top - heading.boundsDp().bottom, 0.5f)
    }

    @Test
    fun aButtonIsDrawnOnlyWhenTheSpecHasAnActionAndATapRunsIt() {
        var taps = 0
        val action = KitAction(KitButtonSpec("Create note")) { taps++ }
        val words = KitEmptySpec("Create a new note", "Capture your thoughts.")
        val (_, plain) = show(Viewport.REFERENCE, "QuickNote", words)
        assertTrue("no action, no button", plain.all<Button>().isEmpty())
        val (_, withAction) = show(Viewport.REFERENCE, "QuickNote", words.copy(action = action))
        val button = withAction.all<Button>().single()
        assertEquals("Create note", button.text.toString())
        assertEquals(380f, button.boundsDp().width(), 1f)
        pages.tap(button, xDp = 100f)
        Thread.sleep(SETTLE_MS)
        assertEquals(1, taps)
    }

    private fun shoot(
        name: String,
        viewport: Viewport,
        pageTitle: String,
        spec: KitEmptySpec,
    ) {
        show(viewport, pageTitle, spec)
        assertTrue(harness.shoot("kit-empty-$name-${viewport.label}", logcat = true).length() > 0)
    }

    @Test
    fun theAssistantEmptyStateAt412x915Font100() = shoot("assistant-light", Viewport.REFERENCE, "Assistant", assistant)

    @Test
    fun theTodoEmptyStateAt412x915Font100() = shoot("todo-light", Viewport.REFERENCE, "To-do list", todo)

    @Test
    fun theAssistantEmptyStateAt360x640Font200() = shoot("assistant-light", Viewport.SMALL_200, "Assistant", assistant)

    @Test
    fun theAssistantEmptyStateAt412x915Dark() {
        display.shell("cmd uimode night yes")
        try {
            Thread.sleep(SETTLE_MS * 2)
            shoot("assistant-dark", Viewport.REFERENCE, "Assistant", assistant)
        } finally {
            backToTheNightModeOfBefore()
        }
    }

    private companion object {
        private const val SETTLE_MS = 1_000L
    }
}
