// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.conversation.ChatAgent
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.conversation.ChatMessage
import app.hudcompanion.conversation.ChatOrigin
import app.hudcompanion.conversation.ChatState
import app.hudcompanion.conversation.ChatView
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.kit.all
import app.hudcompanion.kit.allViews
import app.hudcompanion.shell.kit.KitAgentChip
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.ui.pages.AssistantFacts
import app.hudcompanion.ui.pages.AssistantHost
import app.hudcompanion.ui.pages.AssistantPage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters

/**
 * The Assistant chat with the agent chip (mockup v2 of 2026-11-15) on the emulator, in the light and the dark theme at
 * 412 x 915 font 100 % and 360 x 640 font 200 %: the tab's real page, fed with fixed chat data by a fake owner, one
 * screenshot per state (`T1380SHOT q106-<state>-<theme>-<viewport>`) for the side-by-side sheet. On the way it checks:
 * the chip is one control read `Agent, <name>, <i> of <n>` with the scroll actions; the focus order is field, chip,
 * Send; the list ends above the chip band; a text typed with `work` picked goes there; one agent has no chip and the
 * hint names it; offline, Send is off and the list stays. The methods run by name and the last one only waits, so the
 * screenshot lines of the earlier ones stay readable on the build host until the poll has them.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class AssistantChatScreensInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val harness = ScreenConformance()
    private val nightBefore = display.shell("cmd uimode night").trim()

    /** The tab's page container, found by the first [mount]; later mounts replace its content without a tap. */
    private var pages: ViewGroup? = null

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    /** The tab's owner side, recording every send. */
    private class Owner : AssistantHost {
        val sent = mutableListOf<Pair<String, ChatFilter>>()

        override fun send(
            text: String,
            to: ChatFilter,
        ): Boolean = sent.add(text to to)

        override fun showing(filter: ChatFilter?) = Unit

        override fun switched(
            lane: String,
            on: Boolean,
        ) = Unit

        override fun pickerClosed() = Unit
    }

    private fun agent(lane: String) = ChatAgent(lane, lane, writable = true, unread = 0)

    private fun message(
        id: String,
        mine: Boolean,
        lane: String,
        text: String,
    ) = ChatMessage(id, TIME, mine, lane, lane.takeUnless { mine }, ChatOrigin.TYPED, text, null, ChatState.SENT)

    private fun chat(
        lanes: List<String>,
        lane: String,
    ) = ChatView(
        messages = listOf(message("q1", true, lane, QUESTION), message("a1", false, lane, ANSWER)),
        agents = lanes.map(::agent),
        homeLane = lanes.first(),
    )

    private val up = ConversationState(link = LinkStatus(connected = true))

    /** Opens the Assistant tab and puts the page of [facts] over a fake owner in its place. */
    private fun mount(
        activity: ShellActivity,
        facts: AssistantFacts,
    ): Owner {
        val owner = Owner()
        val into = pages ?: rig.tapTab(activity, ASSISTANT).let { rig.onMain { rig.page(activity).parent.parent } }
        pages = into as ViewGroup
        rig.onMain {
            val screen = AssistantPage.create(activity, KitStyle(activity), owner)
            screen.render(facts)
            into.removeAllViews()
            into.addView(screen.root, FrameLayout.LayoutParams(MATCH, MATCH))
            into.rootView.requestApplyInsets() // as ShellActivity.show() does after a page swap
        }
        rig.settle()
        return owner
    }

    private fun chip(activity: ShellActivity): KitAgentChip = content(activity).all<KitAgentChip>().single()

    private fun field(activity: ShellActivity): KitField = content(activity).all<KitField>().single()

    /** Send, as the composer exposes it: the child of the field's trailing container named `Send` (DICT-3). */
    private fun send(entry: KitField): View {
        val name = rig.target.getString(R.string.app_assistant_send)
        return checkNotNull(entry.trailing).allViews().single { it.contentDescription?.toString() == name }
    }

    private fun content(activity: ShellActivity): View = activity.findViewById(android.R.id.content)

    private fun shot(
        activity: ShellActivity,
        state: String,
        theme: String,
        viewport: Viewport,
    ) = harness.inspect(activity, "q106-$state-$theme", viewport, logcat = true)

    private fun everyState(
        viewport: Viewport,
        dark: Boolean,
    ) {
        display.shell("cmd uimode night ${if (dark) "yes" else "no"}")
        Thread.sleep(NIGHT_MS)
        val theme = if (dark) "dark" else "light"
        val many = chat(LANES, "default")
        val activity = rig.show(viewport)
        mount(activity, AssistantFacts(many, up, available = true))
        val picker = chip(activity)
        rig.onMain { picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null) }
        rig.settle() // the home agent comes first: one step on is default, the agent of this chat
        assertEquals("Agent, default, 2 of 5", rig.onMain { picker.contentDescription.toString() })
        shot(activity, "collapsed-long", theme, viewport)
        rig.onMain { picker.open() }
        rig.settle()
        shot(activity, "open", theme, viewport)
        rig.onMain { picker.close() }
        val keyboard = activity.getSystemService(InputMethodManager::class.java)
        rig.onMain {
            field(activity).input.requestFocus()
            keyboard?.showSoftInput(field(activity).input, 0)
        }
        rig.settle()
        shot(activity, "keyboard", theme, viewport)
        rig.onMain { keyboard?.hideSoftInputFromWindow(field(activity).input.windowToken, 0) }
        mount(activity, AssistantFacts(chat(listOf("assistant"), "assistant"), up, available = true))
        shot(activity, "one-agent", theme, viewport)
        mount(activity, AssistantFacts(many, ConversationState(), available = true))
        shot(activity, "offline", theme, viewport)
        mount(activity, AssistantFacts(ChatView(agents = listOf(agent("assistant"))), up, available = true))
        shot(activity, "empty", theme, viewport)
    }

    @Test
    fun everyStateAt412x915Light() = everyState(Viewport.REFERENCE, dark = false)

    @Test
    fun everyStateAt412x915Dark() = everyState(Viewport.REFERENCE, dark = true)

    @Test
    fun everyStateAt360x640Font200Light() = everyState(Viewport.SMALL_200, dark = false)

    @Test
    fun everyStateAt360x640Font200Dark() = everyState(Viewport.SMALL_200, dark = true)

    @Test
    fun theChipIsOneControlBetweenFieldAndSendAndTheListEndsAboveItsBand() {
        val activity = rig.show()
        mount(activity, AssistantFacts(chat(LANES, "assistant"), up, available = true))
        val picker = chip(activity)
        val entry = field(activity)
        rig.onMain {
            assertEquals("Agent, assistant, 1 of 5", picker.contentDescription.toString())
            assertTrue(picker.isFocusable)
            val expand = checkNotNull(entry.expand) // the expand glyph follows the field, the chip follows it
            assertEquals(entry.input.id, expand.accessibilityTraversalAfter)
            assertEquals(expand.id, picker.accessibilityTraversalAfter)
            assertEquals(picker.id, send(entry).accessibilityTraversalAfter)
            val list = content(activity).all<PageFrame>().single().scroll
            val listBottom = IntArray(2).also(list::getLocationInWindow)[1] + list.height
            val band = IntArray(2).also(picker::getLocationInWindow)[1]
            assertTrue("the list ends at $listBottom, the chip band starts at $band", listBottom <= band)
        }
    }

    @Test
    fun aTextTypedWithDevPickedGoesToDev() {
        val activity = rig.show()
        val owner = mount(activity, AssistantFacts(chat(LANES, "assistant"), up, available = true))
        val picker = chip(activity)
        rig.onMain { picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null) }
        rig.onMain { picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null) }
        rig.settle()
        assertEquals("Agent, work, 3 of 5", rig.onMain { picker.contentDescription.toString() })
        val entry = field(activity)
        rig.onMain { entry.input.setText(TYPED) }
        rig.onMain { send(entry).performClick() }
        rig.settle()
        assertEquals(listOf(TYPED to ChatFilter.Agent("work")), owner.sent)
        assertEquals("", rig.onMain { entry.value })
    }

    @Test
    fun oneAgentHasNoChipAndTheHintNamesItAndOfflineSendIsOff() {
        val activity = rig.show()
        mount(activity, AssistantFacts(chat(listOf("assistant"), "assistant"), up, available = true))
        rig.onMain {
            assertEquals(View.GONE, chip(activity).visibility)
            assertEquals("Message assistant", field(activity).labelView.text.toString())
        }
        val owner = mount(activity, AssistantFacts(chat(listOf("assistant"), "assistant"), ConversationState(), true))
        val entry = field(activity)
        rig.onMain { entry.input.setText(TYPED) }
        rig.onMain {
            assertFalse(send(entry).isEnabled)
            send(entry).performClick()
        }
        assertTrue(owner.sent.isEmpty())
    }

    @Test
    fun zzHoldTheShotLinesForThePoll() = Thread.sleep(HOLD_MS)

    private companion object {
        private const val HOLD_MS = 45_000L
        private const val ASSISTANT = 1
        private const val NIGHT_MS = 2_000L
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val TIME = 1_763_300_000_000L
        private val LANES = listOf("assistant", "default", "work", "alpha", "beta")
        private const val TYPED = "Thanks, send it"
        private const val QUESTION = "Write a short note to Anna that I'll be late for the stand-up."
        private const val ANSWER =
            "Here is a draft: \"Hi Anna, I have a dentist appointment tomorrow morning, so I will join the stand-up " +
                "about twenty minutes late. Please start without me; I will read the notes and post my update in " +
                "the channel right after. If anything is blocking you, write to me and I will answer from the " +
                "waiting room.\" Shall I send it from your work account, or keep it as a draft for later?"
    }
}
