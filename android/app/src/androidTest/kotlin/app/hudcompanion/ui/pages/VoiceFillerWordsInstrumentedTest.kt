// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.graphics.Rect
import android.graphics.Typeface
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.audio.stt.FillerTables
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conversation.FillerRoster
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.kit.all
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.KitButton
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitSwitch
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

/**
 * The filler word pages of v4 on the emulator, through the real shell and the real settings file: the Voice row
 * `Filler words` shows its value and opens the sub-page; the sub-page lists the roster (own names, list sizes, a
 * switch before the chevron that toggles the language without opening it) and opens each language's page; the master
 * switch off dims every row; an empty roster shows its empty row; `Add language` opens the searchable sheet (typed
 * with the keyboard up: the rows and `Close` stay reachable), a pick adds the language and opens its page; `Other…`
 * opens the `Other language` page, whose errors and `Add` work; `Remove language` takes the language out of the
 * roster. Screens are shot as `T1380SHOT i15b-fillers-*` in logcat.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class VoiceFillerWordsInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val shots = ScreenConformance()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val nightBefore = display.shell("cmd uimode night").trim()
    private val store = SettingsStore(PrefsSettingsStorage(rig.target), SettingsLog {})
    private val seed = listOf("ru", "uk", "en", "fr")

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    /** The state of a first start of v4: the four seed languages, each with its shipped list, all on. */
    @Before
    fun reset() {
        display.shell("cmd uimode night no")
        store.set(SettingKeys.VOICE_FILTER_FILLERS, true)
        seed.forEach { store.set(requireNotNull(SettingKeys.fillerWords(it)), FillerTables.shipped(it)) }
        ADDED.forEach { store.set(requireNotNull(SettingKeys.fillerWords(it)), emptyList()) }
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, seed)
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER, seed)
    }

    @After
    fun restoreNight() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun str(
        id: Int,
        vararg args: Any,
    ) = rig.target.getString(id, *args)

    private fun plural(
        id: Int,
        n: Int,
    ) = rig.target.resources.getQuantityString(id, n, n)

    private fun row(
        activity: ShellActivity,
        title: String,
    ): ListRow = rig.onMain { rig.page(activity).all<ListRow>().single { it.titleView.text.toString() == title } }

    private fun summary(row: ListRow): String = rig.onMain { row.summaryView?.text.toString() }

    private fun value(row: ListRow): List<String> = rig.onMain { row.all<TextView>().map { it.text.toString() } }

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

    private fun node(text: String): AccessibilityNodeInfo? =
        instrumentation.uiAutomation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByText(text)
            ?.firstOrNull { it.text?.toString() == text }

    /** Taps [text] in the window in front; a row below the fold (the sheet's `Other…`) is scrolled into view first. */
    private fun tapNode(text: String) {
        var node = checkNotNull(node(text)) { "no '$text' in the window in front" }
        if (!node.isVisibleToUser) {
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
            rig.settle()
            node = checkNotNull(node(text)) { "no '$text' after the scroll" }
        }
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        display.shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
        rig.settle()
    }

    private fun voice(): ShellActivity {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS_TAB)
        tap(activity, row(activity, str(R.string.app_settings_voice)))
        return activity
    }

    private fun fillers(): ShellActivity {
        val activity = voice()
        tap(activity, row(activity, str(R.string.app_voice_filler_row)))
        return activity
    }

    /** The own name of [code] as the sub-page titles its row. */
    private fun own(code: String): String =
        requireNotNull(LanguageNames.entryOf(code, FillerWordsPage.uiLocale(rig.target))).native

    private fun nameOf(code: String): String = FillerWordsPage.nameOf(rig.target, code)

    private fun hostOf(row: ListRow): View = rig.onMain { row.all<KitSwitch>().single().parent as View }

    private fun words(code: String) = store.get(requireNotNull(SettingKeys.fillerWords(code)))

    /**
     * The part of [label]'s row title in the Add language sheet that is bold AND drawn on the chip (a replacement
     * span over the same letters), read from the sheet's own window; null when the title has no such part.
     */
    private fun marked(label: String): String? =
        rig.onMain {
            val title =
                WindowInspector
                    .getGlobalWindowViews()
                    .flatMap { it.all<TextView>() }
                    .single { it.text.toString() == label }
            val text = title.text as? Spanned ?: return@onMain null
            val bold =
                text.getSpans(0, text.length, StyleSpan::class.java).singleOrNull { it.style == Typeface.BOLD }
                    ?: return@onMain null
            val chip = text.getSpans(0, text.length, ReplacementSpan::class.java).singleOrNull() ?: return@onMain null
            val letters = text.getSpanStart(bold) until text.getSpanEnd(bold)
            if (letters == text.getSpanStart(chip) until text.getSpanEnd(chip)) text.substring(letters) else null
        }

    private fun addTap(activity: ShellActivity) {
        val label = str(R.string.app_voice_words_add)
        tap(activity, rig.onMain { rig.page(activity).all<KitButton>().single { it.text.toString() == label } })
    }

    @Test
    fun aTheVoiceRowShowsTheValueAndOpensTheSubPage() {
        val activity = voice()
        val filler = row(activity, str(R.string.app_voice_filler_row))
        assertTrue(plural(R.plurals.app_voice_filler_value_on, 4) in value(filler))
        assertNotNull("a chevron", rig.onMain { filler.chevronView })
        tap(activity, filler)
        assertEquals(str(R.string.app_voice_filler_row), rig.title(activity))
        assertEquals("no bottom bar on a sub-page", View.GONE, rig.onMain { rig.bar(activity).visibility })
        tap(activity, hostOf(row(activity, own("uk"))))
        rig.pressBack()
        assertEquals(str(R.string.app_voice_title), rig.title(activity))
        val again = row(activity, str(R.string.app_voice_filler_row))
        assertTrue("the value is read again", plural(R.plurals.app_voice_filler_value_on, 3) in value(again))
        tap(activity, again)
        tap(activity, row(activity, str(R.string.app_voice_filter)))
        rig.pressBack()
        assertTrue(str(R.string.app_voice_filler_value_off) in value(row(activity, str(R.string.app_voice_filler_row))))
    }

    @Test
    fun bTheSubPageListsTheRosterWithSizesAndEachRowOpensItsPage() {
        val activity = fillers()
        val rows = seed.map { row(activity, own(it)) }
        val ys = rows.map { r -> rig.onMain { IntArray(2).also { r.getLocationOnScreen(it) }[1] } }
        assertEquals("roster order", ys.sorted(), ys)
        for (code in seed) {
            val n = FillerTables.shipped(code).size
            assertEquals(code, plural(R.plurals.app_voice_lang_words, n), summary(row(activity, own(code))))
        }
        assertNotNull(row(activity, str(R.string.app_voice_add_title)))
        tap(activity, row(activity, own("ru")))
        assertEquals(str(R.string.app_voice_words_title, nameOf("ru")), rig.title(activity))
        rig.pressBack()
        assertEquals(str(R.string.app_voice_filler_row), rig.title(activity))
    }

    @Test
    fun cTheSwitchTogglesTheLanguageAndNeverOpensItsPage() {
        val activity = fillers()
        val n = FillerTables.shipped("uk").size
        tap(activity, hostOf(row(activity, own("uk"))))
        assertEquals(str(R.string.app_voice_filler_row), rig.title(activity))
        assertEquals(listOf("ru", "en", "fr"), store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
        val words = plural(R.plurals.app_voice_lang_words, n)
        assertEquals(str(R.string.app_voice_lang_words_off, words), summary(row(activity, own("uk"))))
        assertEquals("its words are kept", n, words("uk").size)
        tap(activity, hostOf(row(activity, own("uk"))))
        assertEquals(seed, store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
    }

    @Test
    fun dWithTheMasterOffEveryRowIsDimAndDead() {
        val activity = fillers()
        tap(activity, row(activity, str(R.string.app_voice_filter)))
        assertFalse(store.get(SettingKeys.VOICE_FILTER_FILLERS))
        val dead = (seed.map(::own) + str(R.string.app_voice_add_title)).map { row(activity, it) }
        assertTrue(rig.onMain { dead.none { it.isEnabled } && dead.all { it.alpha < 1f } })
        tap(activity, row(activity, own("ru")))
        assertEquals("a dead row opens nothing", str(R.string.app_voice_filler_row), rig.title(activity))
        assertEquals("the list is not touched", seed, store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
        tap(activity, row(activity, str(R.string.app_voice_filter)))
        val live = seed.map { row(activity, own(it)) }
        assertTrue(rig.onMain { live.all { it.isEnabled } })
    }

    @Test
    fun eAnEmptyRosterShowsItsEmptyRowAndNoFooter() {
        seed.forEach { FillerRoster.removeLanguage(store, it) }
        val activity = fillers()
        val empty = row(activity, str(R.string.app_voice_empty_row))
        assertEquals(str(R.string.app_voice_empty_row_sum), summary(empty))
        assertEquals(str(R.string.app_voice_empty_master_sum), summary(row(activity, str(R.string.app_voice_filter))))
        assertNull("no footer", node(str(R.string.app_voice_languages_note)))
        rig.pressBack()
        val value = value(row(activity, str(R.string.app_voice_filler_row)))
        assertTrue(str(R.string.app_voice_filler_value_none) in value)
    }

    @Test
    fun fAddLanguageSearchesWithTheKeyboardUpAndAPickOpensTheNewPage() {
        val activity = fillers()
        tap(activity, row(activity, str(R.string.app_voice_add_title)))
        assertNotNull("the sheet", node(str(R.string.app_voice_add_close)))
        assertNotNull("Other… is listed", node(str(R.string.app_voice_add_other)))
        tapNode(str(R.string.app_voice_add_search))
        display.shell("input text sv")
        rig.settle()
        shots.shoot("i15b-fillers-light-add-sv", logcat = true)
        val swedish = requireNotNull(LanguageNames.entryOf("sv", FillerWordsPage.uiLocale(rig.target))).label
        val shown = checkNotNull(node(swedish)) { "no $swedish while the keyboard is up" }
        assertTrue("the row stays reachable above the keyboard", shown.isVisibleToUser)
        assertTrue("and Close", checkNotNull(node(str(R.string.app_voice_add_close))).isVisibleToUser)
        assertEquals("the typed letters bold on the chip (frame 7)", "Sv", marked(swedish))
        tapNode(swedish)
        assertTrue("sv" in FillerRoster.roster(store) && "sv" in store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
        assertEquals(str(R.string.app_voice_words_title, nameOf("sv")), rig.title(activity))
        rig.pressBack()
        assertNotNull(row(activity, own("sv")))
    }

    @Test
    fun gARosterLanguageIsAddedAndDeadInTheSheet() {
        val activity = fillers()
        tap(activity, row(activity, str(R.string.app_voice_add_title)))
        tapNode(str(R.string.app_voice_add_search))
        display.shell("input text fran")
        rig.settle()
        val french = requireNotNull(LanguageNames.entryOf("fr", FillerWordsPage.uiLocale(rig.target))).label
        assertNotNull(node(str(R.string.app_voice_add_added)))
        tapNode(french)
        assertEquals("a dead row adds nothing", seed, FillerRoster.roster(store))
        rig.pressBack()
        assertEquals(str(R.string.app_voice_filler_row), rig.title(activity))
    }

    @Test
    fun hOtherLanguageChecksTheCodeAndAddsIt() {
        val activity = fillers()
        tap(activity, row(activity, str(R.string.app_voice_add_title)))
        tapNode(str(R.string.app_voice_add_other))
        assertEquals(str(R.string.app_voice_other_title), rig.title(activity))
        val field = rig.onMain { rig.page(activity).all<KitField>().single() }
        rig.onMain { field.value = "x" }
        addTap(activity)
        assertEquals(str(R.string.app_voice_other_err_code), rig.onMain { field.error?.toString() })
        rig.onMain { field.value = "ru" }
        addTap(activity)
        assertEquals(str(R.string.app_voice_words_err_known), rig.onMain { field.error?.toString() })
        rig.onMain { field.value = "pt-BR" }
        addTap(activity)
        assertTrue("pt" in FillerRoster.roster(store))
        assertEquals(str(R.string.app_voice_words_title, nameOf("pt")), rig.title(activity))
        rig.pressBack()
        assertEquals("the new page replaced Other language", str(R.string.app_voice_filler_row), rig.title(activity))
    }

    @Test
    fun iRemoveLanguageTakesAnAddedLanguageOutOfTheRoster() {
        FillerRoster.addLanguage(store, "it")
        val activity = fillers()
        tap(activity, row(activity, own("it")))
        tap(activity, row(activity, str(R.string.app_voice_lang_remove_row)))
        tapNode(str(R.string.app_voice_words_remove))
        assertFalse("it" in FillerRoster.roster(store))
        assertEquals(str(R.string.app_voice_filler_row), rig.title(activity))
    }

    @Test
    fun mScreenshotTheFillerPagesLight() {
        shoot("light")
    }

    @Test
    fun nScreenshotTheFillerPagesDark() {
        display.shell("cmd uimode night yes")
        shoot("dark")
    }

    /** The Voice page, the sub-page, one language off, the Add language sheet, Other language, as `i15b-fillers-*`. */
    private fun shoot(mode: String) {
        FillerLanguagesModel.set(store, "uk", false)
        val activity = voice()
        shots.shoot("i15b-fillers-$mode-voice", logcat = true)
        tap(activity, row(activity, str(R.string.app_voice_filler_row)))
        shots.shoot("i15b-fillers-$mode-languages", logcat = true)
        tap(activity, row(activity, str(R.string.app_voice_add_title)))
        shots.shoot("i15b-fillers-$mode-add", logcat = true)
        tapNode(str(R.string.app_voice_add_other))
        shots.shoot("i15b-fillers-$mode-other", logcat = true)
        rig.pressBack()
        tap(activity, row(activity, own("ru")))
        shots.shoot("i15b-fillers-$mode-russian", logcat = true)
    }

    @Test
    fun zHoldTheLogcatFilesForTheScreenshotPoll() {
        Thread.sleep(HOLD_MS)
    }

    private companion object {
        const val SETTINGS_TAB = 3
        const val HOLD_MS = 45_000L
        const val REVEAL_MARGIN_PX = 300
        val ADDED = listOf("sv", "pt", "it")
    }
}
