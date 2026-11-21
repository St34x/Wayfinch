// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Finding
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.shell.kit.AppBar
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitSettingRow
import app.hudcompanion.shell.kit.KitSettingRowSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.shell.kit.SectionFooter
import app.hudcompanion.shell.kit.SectionHeader
import app.hudcompanion.shell.kit.SettingBinding
import app.hudcompanion.shell.kit.SettingRowForm
import app.hudcompanion.shell.kit.SettingsSection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * The catalog section of the settings elements (design settings sub-pages, shared elements E1 and frames F6 / F7):
 * rows bound to a key or a live glasses value with a chevron, a value, a switch and the read-only value, and
 * sections with a header, a card and a footer line. Measures them against the design's numbers, taps them, reads what
 * TalkBack reads, and shoots both pages light and dark (`T1380SHOT` lines in logcat) for the side-by-side sheet.
 */
class KitSettingRowsInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val pages = KitPages(rig)
    private val harness = ScreenConformance()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val nightBefore = display.shell("cmd uimode night").trim()

    private class MapStorage : SettingsStorage {
        val map = mutableMapOf<String, String>()

        override fun read(name: String): String? = map[name]

        override fun write(
            name: String,
            text: String,
        ) {
            map[name] = text
        }
    }

    /** A live glasses value: [known] null until the glasses report; [accept] false makes the gate refuse a write. */
    private class Glasses<T>(
        var known: T?,
        var accept: Boolean = true,
    ) {
        var writes = 0
        private val listeners = mutableListOf<() -> Unit>()
        val binding: SettingBinding<T> =
            SettingBinding.live(
                read = { known },
                write = { value ->
                    writes += 1
                    if (accept) known = value
                    accept
                },
                listen = { onChange ->
                    listeners += onChange
                    AutoCloseable { listeners -= onChange }
                },
            )

        fun report(value: T) {
            known = value
            listeners.toList().forEach { it() }
        }
    }

    private val storage = MapStorage()
    private val store = SettingsStore(storage, SettingsLog {})
    private var opened = 0

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun autoRow(
        activity: Activity,
        style: KitStyle,
        title: String,
    ): KitSettingRow<Boolean> =
        KitSettingRow(
            activity,
            style,
            KitSettingRowSpec(title, SettingBinding.ofKey(store, SettingKeys.BRIGHTNESS_AUTO), SettingRowForm.Toggle()),
        )

    private fun intRow(
        activity: Activity,
        style: KitStyle,
        title: String,
        glasses: Glasses<Int>,
    ): KitSettingRow<Int> =
        KitSettingRow(
            activity,
            style,
            KitSettingRowSpec(title, glasses.binding, SettingRowForm.Value({ "$it s" }, onOpen = { opened += 1 })),
        )

    private fun plain(
        activity: Activity,
        style: KitStyle,
        title: String,
    ): ListRow =
        ListRow(activity, style, RowContent(title, trailing = RowTrailing.Chevron)).apply { setOnClickListener { } }

    /** The card of the design's shared elements E1: chevron, value + chevron, switch, read-only value. */
    private fun elements(
        activity: Activity,
        style: KitStyle,
    ): PageFrame {
        store.set(SettingKeys.VOICE_REPLY_HOLD_S, 5)
        val version = SettingBinding.live({ "1.0 (5336)" }, { false }, { AutoCloseable {} })
        val rows =
            listOf(
                plain(activity, style, "Display"),
                KitSettingRow(
                    activity,
                    style,
                    KitSettingRowSpec(
                        "Display time",
                        SettingBinding.ofKey(store, SettingKeys.VOICE_REPLY_HOLD_S),
                        SettingRowForm.Value({ "${it}s" }, onOpen = { opened += 1 }),
                    ),
                ),
                autoRow(activity, style, "Auto display"),
                KitSettingRow(
                    activity,
                    style,
                    KitSettingRowSpec("Software version", version, SettingRowForm.Value({ it })),
                ),
            )
        val frame = PageFrame(activity, style, "Shared elements", null)
        frame.addSettings(listOf(SettingsSection(rows)))
        return frame
    }

    /** Weather (F6): a header, a card of two rows and a footer line (the units card waits for the check trailing). */
    private fun weather(
        activity: Activity,
        style: KitStyle,
    ): PageFrame {
        val location =
            ListRow(
                activity,
                style,
                RowContent(
                    "Weather location",
                    "Coarse location for the forecast",
                    trailing = RowTrailing.Value("Allowed", chevron = true),
                ),
            ).apply { setOnClickListener { } }
        val refresh = Glasses(30)
        val every =
            KitSettingRow(
                activity,
                style,
                KitSettingRowSpec(
                    "Refresh every",
                    refresh.binding,
                    SettingRowForm.Value({ "$it min" }, onOpen = { opened += 1 }),
                ),
            )
        val frame = PageFrame(activity, style, "Weather and units", {})
        frame.addSettings(
            listOf(
                SettingsSection(listOf(location, every), header = "Weather", footer = "Weather data by Open-Meteo.com"),
            ),
        )
        return frame
    }

    /** Background (F7): a card with no header and a footer line, then a headed card with its footer. */
    private fun background(
        activity: Activity,
        style: KitStyle,
    ): PageFrame {
        val badge =
            KitSettingRow(
                activity,
                style,
                KitSettingRowSpec(
                    "App icon badge",
                    SettingBinding.ofKey(store, SettingKeys.APP_ICON_BADGE),
                    SettingRowForm.Toggle(),
                ),
            )
        val frame = PageFrame(activity, style, "Background", {})
        frame.addSettings(
            listOf(
                SettingsSection(
                    listOf(badge),
                    footer = "The dot on the app icon comes from the link notification; the notification itself stays.",
                ),
                SettingsSection(
                    listOf(intRow(activity, style, "Connect attempt limit", Glasses(40))),
                    header = "Link",
                    footer =
                        "A glasses connect that takes longer is dropped and the next try starts. " +
                            "No limit = waits as long as it takes.",
                ),
            ),
        )
        return frame
    }

    private fun nodeOf(view: View): AccessibilityNodeInfo {
        var node: AccessibilityNodeInfo? = null
        instrumentation.runOnMainSync { node = view.createAccessibilityNodeInfo() }
        return checkNotNull(node)
    }

    @Test
    fun theElementsCardHasTheFourRowsOfTheDesignAtTheirSizesAndPlaces() {
        val (_, page) = pages.show(Viewport.REFERENCE, ::elements)
        val rows = page.all<ListRow>()
        assertEquals(listOf(56, 56, 72, 56), rows.map { Math.round(it.boundsDp().height()) })
        val chevron = checkNotNull(rows[0].chevronView).boundsDp()
        KitChecks.near("chevron width", chevron.width(), 24f)
        KitChecks.near("chevron right", 412 - chevron.right, 32f)
        val chevronOfValue = checkNotNull(rows[1].chevronView).boundsDp()
        val value = rows[1].all<TextView>().last { it.text == "5s" }.boundsDp()
        KitChecks.near("value to chevron", chevronOfValue.left - value.right, 8f)
        val track = checkNotNull(rows[2].switchView).boundsDp()
        KitChecks.near("track right", 412 - track.right, 32f)
        assertEquals("On", rows[2].summaryView?.text.toString())
        val fact = rows[3].all<TextView>().last { it.text == "1.0 (5336)" }.boundsDp()
        KitChecks.near("value right", 412 - fact.right, 32f)
        assertNull("the read-only row has a chevron", rows[3].chevronView)
    }

    @Test
    fun aSectionPutsItsHeaderCardAndFooterLineWhereTheDesignSaysAtEverySize() {
        for (viewport in listOf(Viewport.REFERENCE, Viewport.SMALL_200)) {
            val (_, page) = pages.show(viewport, ::weather)
            val bar = page.all<AppBar>().single().boundsDp()
            val headers = page.all<SectionHeader>().filter { it !is SectionFooter }
            val footers = page.all<SectionFooter>()
            val cards = page.all<Card>()
            assertEquals(Triple(1, 1, 1), Triple(headers.size, footers.size, cards.size))
            KitChecks.near("first header below the bar", headers[0].boundsDp().top - bar.bottom, 16f)
            KitChecks.near("header to card", cards[0].boundsDp().top - headers[0].boundsDp().bottom, 8f)
            KitChecks.near("card to footer", footers[0].boundsDp().top - cards[0].boundsDp().bottom, 8f)
            footerRules(viewport, footers)
            val (_, other) = pages.show(viewport, ::background)
            val bar2 = other.all<AppBar>().single().boundsDp()
            val cards2 = other.all<Card>()
            val footers2 = other.all<SectionFooter>()
            val headers2 = other.all<SectionHeader>().filter { it !is SectionFooter }
            assertEquals(Triple(1, 2, 2), Triple(headers2.size, footers2.size, cards2.size))
            KitChecks.near("a card with no header below the bar", cards2[0].boundsDp().top - bar2.bottom, 16f)
            KitChecks.near("footer of a headerless card", footers2[0].boundsDp().top - cards2[0].boundsDp().bottom, 8f)
            KitChecks.near("footer to the Link header", headers2[0].boundsDp().top - footers2[0].boundsDp().bottom, 24f)
            footerRules(viewport, footers2)
        }
    }

    private fun footerRules(
        viewport: Viewport,
        footers: List<SectionFooter>,
    ) = footers.forEach {
        KitChecks.near("footer text left", it.boundsDp().left + it.dp(it.paddingLeft), 32f)
        assertTrue("footer right ${it.boundsDp().right}", it.boundsDp().right <= viewport.widthDp - 16f + 0.6f)
        assertTrue("the footer text is cut", it.layout.height <= it.height + 2)
    }

    @Test
    fun aTapOnABoundSwitchRowWritesTheKeyAtOnceAndTheSummaryNamesTheState() {
        val (_, page) = pages.show(Viewport.REFERENCE, ::elements)
        val auto = page.all<ListRow>()[2]
        assertEquals("On", auto.summaryView?.text.toString())
        KitChecks.tap(auto, 4f)
        assertEquals("false", storage.map[SettingKeys.BRIGHTNESS_AUTO.name])
        assertEquals("Off", auto.summaryView?.text.toString())
        assertFalse(auto.checked)
        KitChecks.tap(auto, 150f)
        assertEquals("true", storage.map[SettingKeys.BRIGHTNESS_AUTO.name])
        assertTrue(auto.checked)
    }

    @Test
    fun aValueRowThatOpensOpensOnATapAndTheReadOnlyOneIsNoTarget() {
        val (_, page) = pages.show(Viewport.REFERENCE, ::elements)
        val rows = page.all<ListRow>()
        val opens = rows[1]
        val fact = rows[3]
        val before = opened
        KitChecks.tap(opens, 100f)
        assertEquals(before + 1, opened)
        assertEquals("a value row writes nothing itself", "5", storage.map[SettingKeys.VOICE_REPLY_HOLD_S.name])
        assertTrue(opens.isClickable)
        assertFalse("the read-only row is a target", fact.isClickable)
        KitChecks.tap(fact, 100f)
        assertEquals(before + 1, opened)
        assertTrue(nodeOf(fact).isScreenReaderFocusable)
        assertFalse(nodeOf(fact).isClickable)
    }

    @Test
    fun aRefusedGlassesWritePutsTheRowBackAndAValueNotReadYetDisablesIt() {
        val glasses = Glasses(false, accept = false)
        val notRead = Glasses<Int>(null)
        val (_, page) =
            pages.show(Viewport.REFERENCE) { a, s ->
                val spec = KitSettingRowSpec("HeadUp Dashboard", glasses.binding, SettingRowForm.Toggle())
                val toggle = KitSettingRow(a, s, spec)
                PageFrame(a, s, "Glasses values", null).also {
                    it.addSettings(listOf(SettingsSection(listOf(toggle, intRow(a, s, "Not read", notRead)))))
                }
            }
        val (toggle, waiting) = page.all<ListRow>()
        KitChecks.tap(toggle, 4f)
        assertEquals(1, glasses.writes)
        assertFalse("a refused write left the switch on", toggle.checked)
        assertFalse(waiting.isEnabled)
        assertEquals(0.38f, waiting.alpha, 0.01f)
        val before = opened
        KitChecks.tap(waiting, 100f)
        assertEquals("a row not read yet opened something", before, opened)
        pages.change { notRead.report(45) }
        assertTrue("the row is still disabled after the report", waiting.isEnabled)
        assertEquals(1f, waiting.alpha, 0f)
        assertEquals("45 s", waiting.value.toString())
        glasses.accept = true
        KitChecks.tap(toggle, 4f)
        assertTrue(toggle.checked)
    }

    @Test
    fun aBoundSwitchRowIsReadAsASwitchWithItsState() {
        val (_, page) = pages.show(Viewport.REFERENCE, ::elements)
        val node = nodeOf(page.allSwitchRows().single())
        assertEquals("android.widget.Switch", node.className.toString())
        assertTrue(node.isCheckable)
        assertTrue("the switch that is on is not checked", node.isChecked)
    }

    @Test
    fun theElementsPagesConformToTheScreenRulesAtTheBigAndTheSmallWindow() {
        for (viewport in listOf(Viewport.REFERENCE, Viewport.SMALL_200)) {
            for (build in listOf(::elements, ::weather, ::background)) {
                val (activity, _) = pages.show(viewport, build)
                val report = harness.inspect(activity, "kit-settings", viewport)
                val broken = KitChecks.unallowed(report, viewport).filterNot { flushSettingRows(it) }
                assertTrue("T1.380 rules broken: ${report.summary()}", broken.isEmpty())
            }
        }
    }

    /**
     * The flush-row exception of [KitChecks.flushRows] for a settings row: the harness names a box by its class, so a
     * [KitSettingRow] (a [ListRow]) is read as the `ListRow` the exception is written for; the 1 dp divider between two
     * rows of one card is the same finding.
     */
    private fun flushSettingRows(finding: Finding): Boolean =
        KitChecks.flushRows(finding.copy(subject = finding.subject.replace("KitSettingRow", "ListRow")))

    private fun shoot(
        name: String,
        build: (Activity, KitStyle) -> PageFrame,
        viewport: Viewport,
    ) {
        pages.show(viewport, build)
        assertTrue(harness.shoot("kit-settings-$name-${viewport.label}", logcat = true).length() > 0)
    }

    private fun night() {
        display.shell("cmd uimode night yes")
        Thread.sleep(NIGHT_SETTLE_MS)
    }

    @Test
    fun theElementsPageLight() = shoot("elements-light", ::elements, Viewport.REFERENCE)

    @Test
    fun theWeatherPageLight() = shoot("weather-light", ::weather, Viewport.REFERENCE)

    @Test
    fun theBackgroundPageLight() = shoot("background-light", ::background, Viewport.REFERENCE)

    @Test
    fun theElementsPageDark() {
        night()
        shoot("elements-dark", ::elements, Viewport.REFERENCE)
    }

    @Test
    fun theWeatherPageDark() {
        night()
        shoot("weather-dark", ::weather, Viewport.REFERENCE)
    }

    @Test
    fun theBackgroundPageDark() {
        night()
        shoot("background-dark", ::background, Viewport.REFERENCE)
    }

    @Test
    fun theBackgroundPageSmallWindowFont200() = shoot("background-light", ::background, Viewport.SMALL_200)

    private companion object {
        private const val NIGHT_SETTLE_MS = 2_000L
    }
}
