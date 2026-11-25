// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.conversation.EditorFront
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.kit.all
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.ui.AgentChipLoopRig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import java.io.File

/**
 * The full-screen message editor on the device (emulator, no glasses, no link; the real Assistant page of the shell
 * over a fake owner): the glyph opens it with the very same field, text and selection; the collapse glyph and the
 * system Back close it and keep the text; Send from it sends once, closes it and empties the field; with the setting
 * off there is no glyph. COMPOSER-EXPAND spec sections 3 and 11; the keyboard cases and the dictation cases need the
 * emulator's IME and a fake recorder and are the next class of this row.
 */
class AssistantEditorInstrumentedTest {
    private val display = DisplayRig()
    private val rig = AgentChipLoopRig(display)
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = ComposerLimits.store(target)
    private val before = ComposerLimits.read(settings)
    private val made = mutableListOf<File>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.shell.kit)

    @After
    fun back() {
        settings.set(SettingKeys.UI_COMPOSER_EXPAND, before.expand)
        EditorFront.open = false
        made.forEach { it.delete() }
    }

    private fun content(activity: Activity): View = activity.findViewById(android.R.id.content)

    private fun named(
        activity: Activity,
        name: Int,
    ): View? = described(activity, target.getString(name)) { it.visibility == View.VISIBLE }

    private fun described(
        activity: Activity,
        label: String,
        shown: (View) -> Boolean = View::isShown,
    ): View? =
        rig.shell.onMain {
            val found = ArrayList<View>()
            content(activity).findViewsWithText(found, label, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            found.firstOrNull(shown)
        }

    private fun fill(
        field: KitField,
        lines: Int,
    ) = rig.shell.onMain {
        field.input.setText(List(lines) { "line $it" }.joinToString("\n"))
        field.input.setSelection(5, 9)
    }

    private fun press(view: View?) {
        rig.shell.onMain { checkNotNull(view).performClick() }
        rig.shell.settle()
    }

    private fun open(page: AgentChipLoopRig.Mounted): KitField {
        val field = rig.field(page.activity)
        fill(field, LONG)
        rig.shell.settle()
        press(named(page.activity, R.string.app_assistant_expand))
        return field
    }

    @Test
    fun theGlyphOpensTheEditorWithTheSameFieldTextAndSelection() {
        val page = rig.mount(listOf("home", "second"))
        val field = rig.field(page.activity)
        fill(field, LONG)
        rig.shell.settle()
        val text = rig.shell.onMain { field.input.text }
        press(named(page.activity, R.string.app_assistant_expand))
        assertTrue("the editor is open", EditorFront.open)
        assertEquals("one field, not a copy", 1, rig.shell.onMain { content(page.activity).all<KitField>().size })
        assertSame(field, rig.field(page.activity))
        assertSame("the same text object", text, rig.shell.onMain { field.input.text })
        assertEquals(5 to 9, rig.shell.onMain { field.input.selectionStart to field.input.selectionEnd })
        assertTrue("focus stays in the field", rig.shell.onMain { field.input.hasFocus() })
        press(named(page.activity, R.string.app_assistant_collapse))
        assertFalse(EditorFront.open)
        assertSame(field, rig.field(page.activity))
        assertSame(text, rig.shell.onMain { field.input.text })
        assertEquals(5 to 9, rig.shell.onMain { field.input.selectionStart to field.input.selectionEnd })
        assertTrue("focus is back in the field", rig.shell.onMain { field.input.hasFocus() })
        assertEquals("the editor's page is gone", 1, rig.shell.onMain { content(page.activity).all<PageFrame>().size })
    }

    @Test
    fun theEditorsBarHasTheAgentTitleAndTheCollapseGlyphAsItsOneEndAction() {
        val page = rig.mount(listOf("home", "second"))
        open(page)
        val bars = rig.shell.onMain { content(page.activity).all<PageFrame>().map { it.appBar } }
        assertEquals("the page and the editor", 2, bars.size)
        val bar = bars.last()
        assertNull("no back arrow", bar.backButton)
        val collapse = checkNotNull(bar.actionButton) { "the collapse glyph" }
        assertEquals(target.getString(R.string.app_assistant_collapse), collapse.contentDescription)
        val title = rig.shell.onMain { bar.titleView.text.toString() }
        assertTrue("the title names the agent: $title", title.startsWith(MESSAGE))
    }

    @Test
    fun theSystemBackCollapsesAndKeepsTheText() {
        val page = rig.mount(listOf("home", "second"))
        val field = open(page)
        val text = rig.shell.onMain { field.input.text.toString() }
        rig.shell.pressBack()
        rig.shell.settle()
        assertFalse(EditorFront.open)
        assertEquals(text, rig.shell.onMain { field.input.text.toString() })
        assertEquals("the editor is gone", 1, rig.shell.onMain { content(page.activity).all<PageFrame>().size })
    }

    @Test
    fun sendFromTheEditorSendsOnceClosesItAndEmptiesTheField() {
        val page = rig.mount(listOf("home", "second"))
        val field = open(page)
        val text = rig.shell.onMain { field.input.text.toString() }
        press(rig.send(page.activity))
        assertEquals("one message, as typed", listOf(text), page.owner.sent.map { it.first })
        assertFalse(EditorFront.open)
        assertEquals("", rig.shell.onMain { field.input.text.toString() })
        val density = target.resources.displayMetrics.density
        assertEquals("56 dp again", 56, Math.round(rig.shell.onMain { field.height } / density))
    }

    @Test
    fun withTheSettingOffThereIsNoGlyphAndNoEditor() {
        settings.set(SettingKeys.UI_COMPOSER_EXPAND, false)
        val page = rig.mount(listOf("home", "second"))
        fill(rig.field(page.activity), LONG)
        rig.shell.settle()
        assertNull(named(page.activity, R.string.app_assistant_expand))
        assertFalse(EditorFront.open)
    }

    private fun dp(px: Int): Int = Math.round(px / target.resources.displayMetrics.density)

    private fun editors(page: AgentChipLoopRig.Mounted): Int =
        rig.shell.onMain { content(page.activity).all<PageFrame>().size } - 1

    @Test
    fun theFieldShrinksLineByLineAndTheGlyphGoesWhenTheTextFits() {
        val page = rig.mount(listOf("home", "second"))
        val field = rig.field(page.activity)
        fill(field, LONG)
        rig.shell.settle()
        assertNotNull("past the cap the glyph shows", named(page.activity, R.string.app_assistant_expand))
        rig.shell.onMain { field.input.setText("line 0\nline 1") }
        rig.shell.settle()
        assertEquals("two lines: 2 x 24 + 32 dp", 80, dp(rig.shell.onMain { field.height }))
        assertNull("the text fits: no glyph", named(page.activity, R.string.app_assistant_expand))
        assertEquals("the draft is kept", "line 0\nline 1", rig.shell.onMain { field.input.text.toString() })
    }

    @Test
    fun theGlyphAppearingReWrapsNoLineAndCoversNoText() {
        val page = rig.mount(listOf("home", "second"))
        val field = rig.field(page.activity)
        val endBefore = rig.shell.onMain { field.input.paddingEnd }
        fill(field, LONG)
        rig.shell.settle()
        val glyph = named(page.activity, R.string.app_assistant_expand)
        assertNotNull(glyph)
        val end = rig.shell.onMain { field.input.paddingEnd }
        assertEquals("the text width is the same with the glyph", endBefore, end)
        val textEnd = rig.bounds(field.input).right - end
        assertTrue("no text under the glyph's target", rig.bounds(checkNotNull(glyph)).left >= textEnd)
    }

    @Test
    fun theAgentBandKeepsItsFortyEightDpAboveTheField() {
        val page = rig.mount(listOf("home", "second", "third"))
        val field = rig.field(page.activity)
        fill(field, LONG)
        rig.shell.settle()
        val band = rig.bounds(rig.chip(page.activity))
        assertEquals("the band is 48 dp", 48, dp(band.height()))
        assertTrue("the band sits above the field", band.bottom <= rig.bounds(field).top)
    }

    @Test
    fun theEditorsBottomRowHoldsSendAsTheCompactFieldAndTheTextUsesTheFullWidth() {
        val page = rig.mount(listOf("home", "second"))
        val field = open(page)
        val send = rig.bounds(rig.send(page.activity))
        assertEquals("the 48 dp Send target", 48, dp(send.height()))
        assertEquals("4 dp above the field's bottom", 4, dp(rig.bounds(field).bottom - send.bottom))
        assertEquals("16 dp side padding", 16, dp(rig.shell.onMain { field.input.paddingStart }))
        assertEquals("16 dp side padding", 16, dp(rig.shell.onMain { field.input.paddingEnd }))
        assertEquals("the text ends above the 56 dp row", 56, dp(rig.shell.onMain { field.input.paddingBottom }))
    }

    @Test
    fun deletingTheTextInTheEditorKeepsItOpenUntilCollapse() {
        val page = rig.mount(listOf("home", "second"))
        val field = open(page)
        rig.shell.onMain { field.input.setText("x") }
        rig.shell.settle()
        assertTrue("still open", EditorFront.open)
        assertEquals(1, editors(page))
    }

    @Test
    fun twoQuickTapsOpenOneEditorAndATapThenBackEndsClosed() {
        val page = rig.mount(listOf("home", "second"))
        fill(rig.field(page.activity), LONG)
        rig.shell.settle()
        val glyph = named(page.activity, R.string.app_assistant_expand)
        assertNotNull(glyph)
        rig.shell.onMain {
            checkNotNull(glyph).performClick()
            glyph.performClick()
        }
        rig.shell.settle()
        assertEquals("one editor", 1, editors(page))
        rig.shell.pressBack()
        rig.shell.settle()
        assertEquals("none", 0, editors(page))
        assertFalse(EditorFront.open)
        assertEquals("one field", 1, rig.shell.onMain { content(page.activity).all<KitField>().size })
    }

    @Test
    fun theEditorLogsCountsOnlyNeverTheText() {
        val page = rig.mount(listOf("home", "second"))
        val field = rig.field(page.activity)
        fill(field, LONG)
        rig.shell.settle()
        val lines = mutableListOf<String>()
        val editor = rig.shell.onMain { AssistantEditor(page.activity, KitStyle(page.activity)) { lines += it } }
        rig.shell.onMain { editor.open(field, field.parent as ViewGroup, MESSAGE) }
        rig.shell.settle()
        rig.shell.onMain { editor.close() }
        rig.shell.settle()
        assertEquals("two lines: expand, collapse", 2, lines.size)
        assertTrue("a count, not a word: ${lines[0]}", lines[0].matches(Regex("composer: expand lines=\\d+")))
        assertEquals("composer: collapse", lines[1])
        assertTrue("no word of the text", lines.none { it.contains("line ") })
    }

    @Test
    fun aRebuildOfTheActivityClosesTheEditorWithNoCrash() {
        val page = rig.mount(listOf("home", "second"))
        open(page)
        assertTrue(EditorFront.open)
        rig.shell.onMain { page.activity.recreate() }
        rig.shell.settle()
        assertFalse("the page detached: the editor closed", EditorFront.open)
    }

    private fun offline(
        page: AgentChipLoopRig.Mounted,
        lanes: List<String>,
    ) {
        val down = ConversationState(link = LinkStatus(connected = false))
        rig.shell.onMain { page.screen.render(rig.facts(lanes).copy(conversation = down, available = false)) }
        rig.shell.settle()
    }

    @Test
    fun withTheLinkDownTheGlyphIsAtFullStrengthAndOpensTheEditorWhileSendIsDim() {
        val lanes = listOf("home", "second")
        val page = rig.mount(lanes)
        offline(page, lanes)
        fill(rig.field(page.activity), LONG)
        rig.shell.settle()
        val glyph = named(page.activity, R.string.app_assistant_expand)
        assertNotNull(glyph)
        assertEquals("the glyph at full strength", 1f, rig.shell.onMain { checkNotNull(glyph).alpha }, 0.01f)
        val send = rig.send(page.activity)
        assertEquals("Send at 38 %", 0.38f, rig.shell.onMain { send.alpha }, 0.01f)
        assertFalse("Send is dead", rig.shell.onMain { send.isEnabled })
        press(glyph)
        assertTrue("the glyph works offline", EditorFront.open)
    }

    @Test
    fun sendInTheEditorWhileNotReadyIsDimAndDeadAndTheEditorStaysOpen() {
        val lanes = listOf("home", "second")
        val page = rig.mount(lanes)
        offline(page, lanes)
        open(page)
        val send = rig.send(page.activity)
        assertEquals("Send at 38 %", 0.38f, rig.shell.onMain { send.alpha }, 0.01f)
        assertFalse("Send is dead", rig.shell.onMain { send.isEnabled })
        assertTrue("nothing was sent", page.owner.sent.isEmpty())
        assertTrue("the editor stays open", EditorFront.open)
        assertEquals(1, editors(page))
    }

    private fun withFiles(
        page: AgentChipLoopRig.Mounted,
        lanes: List<String>,
        conversation: ConversationState = rig.facts(lanes).conversation,
        messages: Boolean = true,
    ) {
        val facts = rig.facts(lanes)
        val chat = facts.chat.copy(uploadCap = CAP, messages = if (messages) facts.chat.messages else emptyList())
        rig.shell.onMain { page.screen.render(facts.copy(chat = chat, conversation = conversation)) }
        rig.shell.settle()
    }

    /** A file the system picker would return (the debug FileProvider of `cache/logs/`, as the attach class does). */
    private fun picked(
        page: AgentChipLoopRig.Mounted,
        name: String,
    ) {
        val dir = File(target.cacheDir, "logs").apply { mkdirs() }
        val file = File(dir, name).apply { writeBytes(ByteArray(FILE_BYTES)) }
        made += file
        val uri = FileProvider.getUriForFile(target, "${target.packageName}.logexport", file)
        rig.shell.onMain { page.screen.picked(uri) } // what the activity's picker result hands the page
        rig.shell.settle()
    }

    private fun removeOf(
        page: AgentChipLoopRig.Mounted,
        name: String,
    ): View? = described(page.activity, target.getString(R.string.app_assistant_attach_remove, name))

    @Test
    fun theChipRowStaysAtTheTopOfTheFieldInTheEditorItsXWorksAndAPickAddsAChipThere() {
        val lanes = listOf("home", "second")
        val page = rig.mount(lanes)
        withFiles(page, lanes)
        picked(page, FIRST)
        val field = open(page)
        val row = checkNotNull(rig.shell.onMain { field.topRow })
        assertTrue("the chip row shows", rig.shell.onMain { row.isShown })
        val top = rig.bounds(row)
        assertTrue("at the top of the field", top.top - rig.bounds(field).top < top.height())
        assertTrue("above the text", top.bottom <= rig.bounds(field.input).top + field.input.paddingTop)
        picked(page, SECOND)
        assertTrue("the pick returned to the editor", EditorFront.open)
        assertNotNull("the new chip is in the editor's field", removeOf(page, SECOND))
        press(removeOf(page, FIRST))
        assertNull("its x removed the first chip", removeOf(page, FIRST))
        assertNotNull(removeOf(page, SECOND))
        assertTrue("still in the editor", EditorFront.open)
    }

    @Test
    fun aRevocationWhileTheEditorIsOpenClosesItAndWipesTheTextAndTheChips() {
        val lanes = listOf("home", "second")
        val page = rig.mount(lanes)
        withFiles(page, lanes)
        picked(page, FIRST)
        val field = open(page)
        assertTrue(EditorFront.open)
        val revoked = ConversationState(link = LinkStatus(connected = false), revoked = true)
        withFiles(page, lanes, revoked, messages = false) // the store was wiped: no message is left
        assertFalse("the editor closed", EditorFront.open)
        assertEquals("no editor page", 0, editors(page))
        assertEquals("the text is wiped", "", rig.shell.onMain { field.input.text.toString() })
        assertNull("the chip is wiped", removeOf(page, FIRST))
        assertEquals("one field, in the composer", 1, rig.shell.onMain { content(page.activity).all<KitField>().size })
    }

    private companion object {
        const val LONG = 20
        const val MESSAGE = "Message"
        private const val CAP = 10_000_000L
        private const val FILE_BYTES = 2048
        private const val FIRST = "IMG_4021.jpg"
        private const val SECOND = "notes.txt"
    }
}
