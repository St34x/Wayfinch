// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.345 (operator 2026-11-03): the `Link` switch lives in Settings, not on Home. Home (the Prototype screen of this
 * build) holds no switch, no Start button and no call that starts or stops the link; the stopped banner only opens
 * Settings. A source rule with planted negatives; the same is asserted on the built screens in
 * `LinkSwitchPlacementInstrumentedTest`.
 */
class LinkSwitchPlacementRulesTest {
    private val debug = File(androidRoot, "app/src/debug")
    private val home = File(debug, "kotlin/app/hudcompanion/debug/proto/PrototypeActivity.kt").readText()
    private val settings = File(debug, "kotlin/app/hudcompanion/debug/LinkSettingsActivity.kt").readText()
    private val strings =
        File(debug, "res/values")
            .listFiles { f ->
                f.extension == "xml"
            }.orEmpty()
            .map { it.readText() }

    private val control =
        Regex(
            """\bSwitch\b|SwitchCompat|CompoundButton|ToggleButton|\bCheckBox\b|""" +
                """LinkService\.(startLink|stop|keeper)|startForegroundService|\bstartService\b|\.open\(\)""",
        )
    private val startString = Regex(""">\s*Start\b[^<]*<""", RegexOption.IGNORE_CASE)

    private fun homeProblems(source: String) = control.findAll(source).map { it.value }.toList()

    @Test
    fun `Home holds no switch, no Start and no call that starts or stops the link`() {
        assertTrue(home.contains("views.stopped.setOnClickListener"), "the banner moved: the rule would pass vacuously")
        assertEquals(emptyList<String>(), homeProblems(home))
        strings.forEach { assertEquals(emptyList<String>(), startString.findAll(it).map { m -> m.value }.toList()) }
    }

    @Test
    fun `a planted switch, Start call or Start string on Home fails the rule`() {
        val anchor = "views.about.setOnClickListener"
        assertTrue(anchor in home)
        listOf(
            "val s = Switch(this); $anchor",
            "LinkService.startLink(this); $anchor",
            "LinkService.stop(this); $anchor",
            "startForegroundService(Intent()); $anchor",
        ).forEach { new ->
            assertTrue(homeProblems(home.replaceFirst(anchor, new)).isNotEmpty(), "a planted '$new' passed")
        }
        assertTrue(startString.containsMatchIn("""<string name="app_home_start">Start</string>"""))
    }

    @Test
    fun `the Settings page holds the switch and is the caller of start and stop`() {
        assertTrue(
            "Switch(this)" in settings && "LinkService.startLink(this)" in settings &&
                "LinkService.stop(this)" in settings,
        )
        val named = Regex("""startActivity\(Intent\([^,]+,\s*(\w+)::class""")
        val opens = named.findAll(settings).map { it.groupValues[1] }.toList()
        assertEquals(settings.split("startActivity(").size - 1, opens.size, "every screen the page opens is named")
        assertTrue(opens.all { it == "EnrollActivity" }, "the settings page opens only the enrolment screen (RE-1)")
    }
}
