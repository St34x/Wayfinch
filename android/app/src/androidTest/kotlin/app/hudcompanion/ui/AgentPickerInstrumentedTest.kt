// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.graphics.Typeface
import android.os.Looper
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.conversation.AgentPicks
import app.hudcompanion.conversation.ChatAgent
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.conversation.ChatView
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.hermeslink.link.LinkAgents
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.kit.KitChecks
import app.hudcompanion.kit.all
import app.hudcompanion.kit.boundsDp
import app.hudcompanion.shell.kit.AppBar
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.ui.pages.AssistantFacts
import app.hudcompanion.ui.pages.AssistantHost
import app.hudcompanion.ui.pages.AssistantPage
import app.hudcompanion.ui.pages.AssistantScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * The agent picker on the emulator (the robot button of the Assistant's top bar and its [KitSheet]): where the button
 * stands and what it is called, the rows (one per agent, home first, name, about, switch), the home agent's and the
 * last switch's lock (only the switch is dimmed, the row stays a single screen-reader stop), a real tap that moves a
 * switch and tells the owner (nothing is sent, the chat behind redraws only when the sheet has closed), the `New`
 * word, Back and the dimmed page closing the sheet without a button, the empty and the one-agent and the offline
 * sheet, and the sheet in the light and the dark theme as screenshots.
 */
class AgentPickerInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val nightBefore = display.shell("cmd uimode night").trim()
    private var pages: ViewGroup? = null

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun backToTheNightModeOfBefore() {
        rig.onMain { screen?.agentSheet?.dismiss() }
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private class Owner : AssistantHost {
        val sent = mutableListOf<String>()
        val switches = mutableListOf<Pair<String, Boolean>>()
        var closed = 0

        override fun send(
            text: String,
            to: ChatFilter,
        ): Boolean = sent.add(text)

        override fun showing(filter: ChatFilter?) = Unit

        override fun switched(
            lane: String,
            on: Boolean,
        ) {
            switches += lane to on
        }

        override fun pickerClosed() {
            closed++
        }
    }

    private var screen: AssistantScreen? = null
    private val up = ConversationState(link = LinkStatus(connected = true))

    private fun agents(vararg lanes: String): LinkAgents =
        LinkAgents(
            lanes.toList(),
            lanes.associateWith { it },
            mapOf("work" to "Work"),
            mapOf("work" to "Builds and fixes the code", "alpha" to "Keeps the numbers"),
        )

    /** A chat over [list] with the lanes in [on] switched on, [seen] seen, and [home] the home lane. */
    private fun chat(
        list: LinkAgents,
        on: Set<String> = emptySet(),
        seen: Set<String>? = null,
        home: String? = list.lanes.first(),
    ): ChatView {
        val welcomed = AgentPicks().welcomed(list)
        val picks = welcomed.copy(on = on, seen = seen ?: welcomed.seen)
        val known = list.lanes.map { ChatAgent(it, it, writable = true, unread = 0) }
        return ChatView(agents = known, homeLane = home, picks = picks)
    }

    private var activity: ShellActivity? = null

    private fun mount(
        facts: AssistantFacts,
        viewport: Viewport = Viewport.REFERENCE,
    ): Owner {
        val shell = activity ?: rig.show(viewport).also { activity = it }
        val owner = Owner()
        val into = pages ?: rig.tapTab(shell, ASSISTANT).let { rig.onMain { rig.page(shell).parent.parent } }
        pages = into as ViewGroup
        rig.onMain {
            val made = AssistantPage.create(shell, KitStyle(shell), owner)
            made.render(facts)
            into.removeAllViews()
            into.addView(made.root, FrameLayout.LayoutParams(MATCH, MATCH))
            into.rootView.requestApplyInsets()
            screen = made
        }
        rig.settle()
        return owner
    }

    private fun bar(): AppBar = main { content().all<AppBar>().single() }

    private fun content(): View = checkNotNull(screen).root.rootView.findViewById(android.R.id.content)

    private fun robot(): View = checkNotNull(bar().actionButton)

    private fun tapRobot() {
        val button = robot()
        val at = IntArray(2).also(button::getLocationOnScreen)
        KitChecks.tapPx(at[0] + button.width / 2f, at[1] + button.height / 2f)
        rig.settle()
    }

    /** [read] on the main thread: straight away when already there (`runOnMainSync` refuses a call from it). */
    private fun <T> main(read: () -> T): T =
        if (Looper.myLooper() == Looper.getMainLooper()) read() else rig.onMain(read)

    private fun sheet(): KitSheet = checkNotNull(main { screen?.agentSheet }) { "the sheet is not open" }

    private fun rows(): List<ListRow> = main { sheet().frame.all<ListRow>() }

    private fun tapRow(row: ListRow) {
        val at = IntArray(2).also(row::getLocationOnScreen)
        KitChecks.tapPx(at[0] + row.width / 2f, at[1] + row.height / 2f)
        rig.settle()
    }

    private fun summaryOf(row: ListRow): String = row.summaryView?.text.toString()

    private fun rowTitled(title: String): ListRow = rows().first { it.titleView.text == title }

    private fun texts(): List<String> = rig.onMain { sheet().frame.all<TextView>().map { it.text.toString() } }

    private fun open(facts: AssistantFacts): Owner = mount(facts).also { tapRobot() }

    private fun five() = agents("assistant", "default", "work", "alpha", "beta")

    @Test
    fun theRobotButtonIsAt4DpFromTheEdgeIs48DpAndNamedByTheCounts() {
        mount(AssistantFacts(chat(five(), on = setOf("assistant", "work")), up, true))
        val box = robot().boundsDp()
        val window = content().boundsDp().right
        assertEquals("48 dp wide", 48f, box.width(), 0.6f)
        assertEquals("48 dp high", 48f, box.height(), 0.6f)
        assertEquals("4 dp from the edge", window - 4f, box.right, 0.6f)
        assertEquals("Agents, 2 of 5 on", rig.onMain { robot().contentDescription.toString() })
        val titleEnd = rig.onMain { bar().titleView.boundsDp().right }
        assertTrue("the title ends where the button starts", titleEnd <= box.left)
    }

    @Test
    fun theRobotButtonIsThereBeforeAnyListAndWithOneAgentAndSaysSo() {
        mount(AssistantFacts(ChatView(), ConversationState(), false))
        assertEquals("Agents", rig.onMain { robot().contentDescription.toString() })
        assertTrue(rig.onMain { robot().isShown && robot().isClickable })
        mount(AssistantFacts(chat(agents("assistant")), up, true))
        assertEquals("Agents, 1 of 1 on", rig.onMain { robot().contentDescription.toString() })
    }

    @Test
    fun aTapOnTheRobotOpensOneRowPerAgentHomeFirstWithNameAndAboutAndNoButtons() {
        open(AssistantFacts(chat(five(), on = setOf("assistant")), up, true))
        val rows = rows()
        val titles = rows.map { it.titleView.text.toString() }
        assertEquals(listOf("assistant", "default", "Work", "alpha", "beta"), titles)
        assertTrue(summaryOf(rows[2]), summaryOf(rows[2]).startsWith("Builds and fixes the code"))
        assertEquals("a row with no about has no summary line", null, rows[4].summaryView)
        rig.onMain {
            assertEquals("Agents", sheet().titleView.text.toString())
            assertNull(sheet().confirmButton)
            assertNull(sheet().dismissButton)
            assertEquals(listOf(true, false, false, false, false), rows.map { it.checked })
        }
    }

    @Test
    fun theHomeRowIsLockedByItsSwitchAloneAndReadsAsOneDisabledSwitch() {
        open(AssistantFacts(chat(five(), on = setOf("assistant")), up, true))
        val (home, other) = rows().let { it[0] to it[2] }
        rig.onMain {
            assertTrue(home.locked)
            assertEquals("the switch alone is at 38 %", 0.38f, checkNotNull(home.switchView).alpha, 0.01f)
            assertEquals("the row text is in full colour", 1f, home.alpha, 0f)
            assertEquals(1f, home.titleView.alpha, 0f)
            assertEquals(1f, checkNotNull(home.summaryView).alpha, 0f)
            assertEquals(1f, checkNotNull(other.switchView).alpha, 0f)
            assertFalse("a locked row is no target", home.isClickable)
        }
        assertTrue(summaryOf(home), summaryOf(home) == "Home agent: voice and the glasses answer here")
        val node = rig.onMain { home.createAccessibilityNodeInfo() }
        assertEquals("android.widget.Switch", node.className.toString())
        assertTrue("checked: on", node.isChecked)
        assertFalse("announced as disabled", node.isEnabled)
        val free = rig.onMain { other.createAccessibilityNodeInfo() }
        assertTrue(free.isEnabled)
        assertFalse(free.isChecked)
        assertTrue("one stop per row", KitChecks.spokenName(home).contains("assistant"))
    }

    @Test
    fun aRealTapOnASwitchRowMovesItTellsTheOwnerSendsNothingAndTheChatRedrawsOnlyAtClose() {
        val owner = open(AssistantFacts(chat(five(), on = setOf("assistant")), up, true))
        val work = rows()[2]
        tapRow(work)
        assertTrue(rig.onMain { work.checked })
        assertEquals(listOf("work" to true), owner.switches)
        assertTrue("no frame leaves", owner.sent.isEmpty())
        val facts = AssistantFacts(chat(five(), on = setOf("assistant", "work")), up, true)
        rig.onMain { checkNotNull(screen).render(facts) }
        val name = rig.onMain { robot().contentDescription.toString() }
        assertEquals("not redrawn under the sheet", "Agents, 1 of 5 on", name)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        rig.settle()
        assertEquals("Agents, 2 of 5 on", rig.onMain { robot().contentDescription.toString() })
        assertEquals(1, owner.closed)
    }

    @Test
    fun aTapOnTheLockedHomeRowDoesNothing() {
        val owner = open(AssistantFacts(chat(five(), on = setOf("assistant")), up, true))
        tapRow(rows()[0])
        assertTrue(owner.switches.isEmpty())
        assertTrue(rig.onMain { rows()[0].checked })
    }

    @Test
    fun withTheHomeAgentMissingTheLastSwitchOnIsLockedAndUnlocksWhenAnotherComesOn() {
        val list = agents("default", "work", "alpha")
        open(AssistantFacts(chat(list, on = setOf("work"), home = "assistant"), up, true))
        assertTrue("work is the last on: locked", rowTitled("Work").locked)
        assertTrue(summaryOf(rowTitled("Work")).endsWith("At least one agent stays on"))
        tapRow(rowTitled("alpha"))
        assertFalse("another is on: work is free", rowTitled("Work").locked)
        assertFalse(rowTitled("alpha").locked)
        tapRow(rowTitled("alpha"))
        assertTrue("alpha off again: work is the last", rowTitled("Work").locked)
        assertFalse("alpha is still off", rowTitled("alpha").checked)
    }

    @Test
    fun aNewAgentIsOffAndItsLineStartsWithTheBoldWordNew() {
        val list = agents("assistant", "work", "alpha")
        open(AssistantFacts(chat(list, on = setOf("assistant"), seen = setOf("assistant", "work")), up, true))
        val alpha = rowTitled("alpha")
        val text = checkNotNull(alpha.summaryView).text
        assertEquals("New · Keeps the numbers", text.toString())
        val bold = (text as Spanned).getSpans(0, text.length, StyleSpan::class.java).single()
        assertEquals(Typeface.BOLD, bold.style)
        assertEquals("the span covers the word New", 3, text.getSpanEnd(bold))
        assertFalse(alpha.checked)
        assertFalse("a seen agent has no mark", summaryOf(rowTitled("Work")).startsWith("New"))
    }

    @Test
    fun backAndATapOnTheDimmedPageCloseTheSheetAndNoButtonIsNeeded() {
        val owner = open(AssistantFacts(chat(five(), on = setOf("assistant")), up, true))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        rig.settle()
        assertNull(rig.onMain { screen?.agentSheet })
        assertEquals(1, owner.closed)
        tapRobot()
        assertNotNull(rig.onMain { screen?.agentSheet })
        KitChecks.tapScreen(SCRIM_X_DP, SCRIM_Y_DP)
        rig.settle()
        assertNull(rig.onMain { screen?.agentSheet })
        assertEquals(2, owner.closed)
    }

    @Test
    fun theSheetSaysSoWithNoListOfflineAndWithOneAgent() {
        open(AssistantFacts(ChatView(), ConversationState(), false))
        val empty = rig.onMain { sheet().frame.all<TextView>().map { it.text.toString() } }
        assertTrue(empty.toString(), "No agents yet" in empty)
        assertTrue("The list comes from your server when the phone connects." in empty)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        rig.settle()
        mount(AssistantFacts(chat(five(), on = setOf("assistant")), ConversationState(), true))
        tapRobot()
        assertTrue("Showing the last known list" in texts())
        assertEquals("the switches still work offline", 5, rows().size)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        rig.settle()
        mount(AssistantFacts(chat(agents("assistant")), up, true))
        tapRobot()
        assertTrue("Your server offers one agent." in texts())
        assertEquals(1, rows().size)
    }

    private fun shoot(dark: Boolean) {
        display.shell("cmd uimode night ${if (dark) "yes" else "no"}")
        Thread.sleep(NIGHT_MS)
        val theme = if (dark) "dark" else "light"
        val list = agents("assistant", "default", "work", "alpha", "beta")
        val seen = setOf("assistant", "default", "work", "beta")
        open(AssistantFacts(chat(list, on = setOf("assistant", "work"), seen = seen), up, true))
        ScreenConformance().shoot("agent-picker-sheet-$theme", logcat = true)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        rig.settle()
    }

    @Test
    fun theSheetOnScreenshotsInTheLightTheme() = shoot(dark = false)

    @Test
    fun theSheetOnScreenshotsInTheDarkTheme() = shoot(dark = true)

    @Test
    fun zzHoldTheShotLinesForThePoll() = Thread.sleep(HOLD_MS)

    private companion object {
        private const val HOLD_MS = 45_000L
        private const val ASSISTANT = 1
        private const val NIGHT_MS = 2_000L
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val SCRIM_X_DP = 206f
        private const val SCRIM_Y_DP = 120f
    }
}
