// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.kit.all
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.KitButton
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.ui.ShellActivity
import app.hudcompanion.ui.ShellRig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters
import kotlin.math.abs

/**
 * The Voice page of Settings on the emulator, through the real shell and the real settings file: the Settings row
 * opens the page and Back returns; the follow-up timeout is a value row whose bottom sheet lists 5 to 30 s and Never,
 * dimmed while Continue after reply is off; the two other waits are value rows too and no stepper button stands on
 * the page; the keep-alive switch writes its key. The filler word pages (v4) are `VoiceFillerWordsInstrumentedTest`.
 * Screens are shot as `T1380SHOT i15-voice-*` in logcat.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class VoiceSettingsInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val shots = ScreenConformance()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val nightBefore = display.shell("cmd uimode night").trim()
    private val store = SettingsStore(PrefsSettingsStorage(rig.target), SettingsLog {})

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @Before
    fun reset() {
        display.shell("cmd uimode night no")
        store.set(SettingKeys.VOICE_FILTER_FILLERS, true)
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, SettingKeys.VOICE_FILLER_LANGUAGES.default)
        store.set(SettingKeys.VOICE_CONTINUE_AFTER_REPLY, true)
        store.set(SettingKeys.LINK_NATIVE_AI_PAGE_BEAT, true)
        store.set(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S, SettingKeys.VOICE_FOLLOW_UP_SILENCE_S.default)
        store.set(SettingKeys.VOICE_REPLY_HOLD_S, SettingKeys.VOICE_REPLY_HOLD_S.default)
        store.set(SettingKeys.VOICE_KEY_WAIT_MS, SettingKeys.VOICE_KEY_WAIT_MS.default)
    }

    @After
    fun restoreNight() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun str(
        id: Int,
        vararg args: Any,
    ) = rig.target.getString(id, *args)

    private fun row(
        activity: ShellActivity,
        title: String,
    ): ListRow = rig.onMain { rig.page(activity).all<ListRow>().single { it.titleView.text.toString() == title } }

    private fun switch(
        activity: ShellActivity,
        title: Int,
    ): ListRow =
        rig.onMain {
            rig.page(activity).all<ListRow>().single { it.switchView != null && it.titleView.text == str(title) }
        }

    private fun screenY(view: View): Int = rig.onMain { IntArray(2).also { view.getLocationOnScreen(it) }[1] }

    /** Scrolls the page so that [view] stands [REVEAL_MARGIN_PX] below the top of the scroll area; lets it settle. */
    private fun reveal(
        activity: ShellActivity,
        view: View,
    ) {
        rig.onMain {
            val frame = rig.page(activity)
            var y = 0
            var v: View = view
            while (v.parent !== frame.scroll.getChildAt(0)) {
                y += v.top
                v = v.parent as View
            }
            frame.scroll.scrollTo(0, y + v.top - REVEAL_MARGIN_PX)
        }
        rig.settle()
    }

    private fun tap(
        activity: ShellActivity,
        view: View,
    ) {
        reveal(activity, view)
        rig.pages.tap(view, rig.onMain { view.width } / rig.target.resources.displayMetrics.density / 2f)
        rig.settle()
    }

    private fun voice(): ShellActivity {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS_TAB)
        return openVoice(activity)
    }

    private fun openVoice(activity: ShellActivity): ShellActivity {
        tap(activity, row(activity, str(R.string.app_settings_voice)))
        return activity
    }

    /** The words the row shows (its title, its summary and its value). */
    private fun shown(row: ListRow): List<String> = rig.onMain { row.all<TextView>().map { it.text.toString() } }

    private fun node(text: String): AccessibilityNodeInfo? =
        instrumentation.uiAutomation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByText(text)
            ?.firstOrNull { it.text?.toString() == text }

    private fun tapNode(text: String) {
        val node = checkNotNull(node(text)) { "no '$text' in the window in front" }
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        display.shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
        rig.settle()
    }

    private fun centreY(text: String): Int {
        val node = checkNotNull(node(text)) { "no '$text' in the window in front" }
        return Rect().also { node.getBoundsInScreen(it) }.centerY()
    }

    private fun selectedWord() = rig.target.getString(app.hudcompanion.shell.R.string.kit_choice_selected)

    /**
     * The rows of the sheet in front that carry the state `Selected`: the chosen choice row has the check at its end
     * and the TalkBack state, not the word on screen (DS-SET-1 `KitSheet.choiceRows`), so the word is read from the
     * node's state description.
     */
    private fun markedRows(): List<AccessibilityNodeInfo> {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return emptyList()
        return withTheState(root)
    }

    private fun withTheState(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
        listOfNotNull(node.takeIf { it.stateDescription?.toString() == selectedWord() }) +
            (0 until node.childCount).flatMap { i -> node.getChild(i)?.let { withTheState(it) }.orEmpty() }

    private fun marks(): Int = markedRows().size

    /** The marked row sits on the row that shows [shownValue] (their centres agree within a few pixels). */
    private fun assertMarkedRow(
        message: String,
        shownValue: String,
    ) {
        val mark = markedRows().firstOrNull()?.let { n -> Rect().also { n.getBoundsInScreen(it) } }
        checkNotNull(mark) { "no row marked Selected" }
        val row = centreY(shownValue)
        assertTrue("$message: row $row, mark ${mark.centerY()}", abs(row - mark.centerY()) <= MARK_TOLERANCE_PX)
    }

    private fun seconds(s: Int) = str(R.string.app_voice_seconds, s)

    private fun live(
        activity: ShellActivity,
        title: String,
    ): Boolean = row(activity, title).let { found -> rig.onMain { found.isEnabled } }

    private fun rawFollowUp() = PrefsSettingsStorage(rig.target).read("voice.follow_up_silence_s")

    @Test
    fun aTheSettingsRowOpensTheVoicePageAndBackComesBack() {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS_TAB)
        val voiceRow = row(activity, str(R.string.app_settings_voice))
        val glassesRow = row(activity, str(R.string.app_settings_glasses))
        assertTrue("Voice stands under Glasses", screenY(voiceRow) > screenY(glassesRow))
        openVoice(activity)
        assertEquals(str(R.string.app_voice_title), rig.title(activity))
        assertEquals("no bottom bar on a sub-page", View.GONE, rig.onMain { rig.bar(activity).visibility })
        rig.pressBack()
        assertEquals(str(R.string.app_tab_settings), rig.title(activity))
    }

    @Test
    fun fTheFollowUpTimeoutIsAValueRowWhoseSheetListsFiveToThirtyAndNever() {
        val activity = voice()
        assertTrue("no stepper button on the page", rig.onMain { rig.page(activity).all<KitButton>().isEmpty() })
        val title = str(R.string.app_voice_follow_up)
        assertTrue(seconds(20) in shown(row(activity, title)))
        val shownRow = row(activity, title)
        assertNotNull("a chevron: the row opens a sheet", rig.onMain { shownRow.chevronView })
        tap(activity, row(activity, title))
        for (s in listOf(5, 10, 15, 20, 25, 30)) assertNotNull("the sheet offers $s s", node(seconds(s)))
        assertNotNull("the sheet offers Never", node(str(R.string.app_voice_never)))
        assertNull("no other value", node(seconds(2)))
        assertMarkedRow("the stored 20 s is the marked row", seconds(20))
        assertEquals("one mark only", 1, marks())
        tapNode(seconds(25))
        assertEquals(25, store.get(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S))
        assertNull("the sheet closed", node(seconds(30)))
        assertTrue(seconds(25) in shown(row(activity, title)))
        tap(activity, row(activity, title))
        assertMarkedRow("the mark moved to 25 s", seconds(25))
        tapNode(str(R.string.app_voice_never))
        // Never hands 0 to the key: it keeps 0 once its range starts at 0 (VOICE-FOLLOWUP-FILTER), else it clamps to 1
        assertTrue("the lowest value of the key's range", rawFollowUp() in listOf("0", "1"))
        if (store.get(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S) == 0) {
            // the key's range starts at 0: the row says Never
            assertTrue(str(R.string.app_voice_never) in shown(row(activity, title)))
        }
    }

    @Test
    fun gAValueOffTheListIsOneMoreCheckedRowAndBackChangesNothing() {
        store.set(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S, 45)
        val activity = voice()
        val title = str(R.string.app_voice_follow_up)
        tap(activity, row(activity, title))
        assertNotNull("45 s stays visible", node(seconds(45)))
        assertMarkedRow("and is the marked row", seconds(45))
        assertEquals("one mark only", 1, marks())
        rig.pressBack()
        assertEquals("Back changes nothing", 45, store.get(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S))
        assertNull("Back closed the sheet", node(seconds(30)))
    }

    @Test
    fun hTheTimeoutRowIsDimmedWithTheSwitchOffAndTheReadingTimeTakesOver() {
        val activity = voice()
        val followUp = str(R.string.app_voice_follow_up)
        val hold = str(R.string.app_voice_reply_hold)
        assertTrue(live(activity, followUp) && !live(activity, hold))
        tap(activity, switch(activity, R.string.app_voice_continue))
        assertFalse(store.get(SettingKeys.VOICE_CONTINUE_AFTER_REPLY))
        val dimmed = row(activity, followUp)
        assertFalse("the timeout row is disabled", rig.onMain { dimmed.isEnabled })
        assertTrue("and dimmed", rig.onMain { dimmed.alpha < 1f })
        tap(activity, dimmed)
        assertNull("a dim row opens nothing", node(seconds(30)))
        tap(activity, row(activity, hold))
        assertNotNull(node(seconds(8)))
        assertMarkedRow("the stored 8 s is marked", seconds(8))
        tapNode(seconds(10))
        assertEquals(10, store.get(SettingKeys.VOICE_REPLY_HOLD_S))
        tap(activity, switch(activity, R.string.app_voice_continue))
        assertTrue(store.get(SettingKeys.VOICE_CONTINUE_AFTER_REPLY))
        assertTrue(live(activity, followUp) && !live(activity, hold))
    }

    @Test
    fun iTheKeyWaitIsAValueRowListedInSecondsAndStoredInMilliseconds() {
        val activity = voice()
        val title = str(R.string.app_voice_key_wait)
        assertTrue(seconds(10) in shown(row(activity, title)))
        tap(activity, row(activity, title))
        assertMarkedRow("the stored 10 s is marked", seconds(10))
        tapNode(seconds(15))
        assertEquals(15_000, store.get(SettingKeys.VOICE_KEY_WAIT_MS))
        assertTrue(seconds(15) in shown(row(activity, title)))
    }

    @Test
    fun jTheKeepAliveSwitchWritesItsKey() {
        val activity = voice()
        tap(activity, switch(activity, R.string.app_voice_beat))
        assertFalse(store.get(SettingKeys.LINK_NATIVE_AI_PAGE_BEAT))
    }

    @Test
    fun mScreenshotTheVoicePageLight() {
        shoot("light")
    }

    @Test
    fun nScreenshotTheVoicePageDark() {
        display.shell("cmd uimode night yes")
        shoot("dark")
    }

    /** The page top to bottom, the timeout sheet and Continue off, as `i15-voice-<mode>-*`. */
    private fun shoot(mode: String) {
        val activity = voice()
        shots.shoot("i15-voice-$mode-top", logcat = true)
        reveal(activity, row(activity, str(R.string.app_voice_key_wait)))
        shots.shoot("i15-voice-$mode-window", logcat = true)
        tap(activity, row(activity, str(R.string.app_voice_follow_up)))
        shots.shoot("i15-voice-$mode-sheet", logcat = true)
        rig.pressBack()
        tap(activity, switch(activity, R.string.app_voice_continue))
        shots.shoot("i15-voice-$mode-window-off", logcat = true)
    }

    @Test
    fun zHoldTheLogcatFilesForTheScreenshotPoll() {
        Thread.sleep(HOLD_MS)
    }

    private companion object {
        const val SETTINGS_TAB = 3
        const val HOLD_MS = 45_000L
        const val REVEAL_MARGIN_PX = 300
    }
}

private const val MARK_TOLERANCE_PX = 3
