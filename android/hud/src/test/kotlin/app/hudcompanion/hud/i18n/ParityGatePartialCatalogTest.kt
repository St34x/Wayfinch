// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opentest4j.AssertionFailedError

class ParityGatePartialCatalogTest {
    private val loader: ClassLoader = HudCatalog::class.java.classLoader
    private val en = HudCatalog.load("en", loader)

    private fun redOf(
        other: HudCatalog,
        fragment: String,
    ) {
        val failure =
            runCatching { assertParity(en, other) }.exceptionOrNull()
                ?: throw AssertionError("the parity gate stayed green, expected a finding with: $fragment")
        assertTrue(failure is AssertionFailedError, failure.toString())
        assertTrue(failure.message.orEmpty().contains(fragment), "${failure.message} must contain: $fragment")
    }

    /** A `seconds` plural with the given quantities, each holding `%1$d` ('§' stands for the dollar sign). */
    private fun secondsOf(vararg quantities: String): String {
        val items = quantities.joinToString("") { """<item quantity="$it">%1§d</item>""" }
        return """<plurals name="seconds">$items</plurals>"""
    }

    private fun alarmIssues(
        tag: String,
        text: String,
    ): List<String> {
        val catalog = plantedCatalog(tag, """<string name="alarm">$text</string>""")
        return HudParity.issues(en, catalog).filter { it.contains("alarm") }
    }

    @Test
    fun `en against itself and the complete test catalogs are green`() {
        assertEquals(emptyList<String>(), HudParity.issues(en, en))
        for (tag in listOf("ru", "uk", "fr")) {
            val issues = HudParity.issues(en, HudCatalog.load(tag, loader))
            assertEquals(emptyList<String>(), issues, tag)
        }
    }

    @Test
    fun `a partial catalog that still works at run time is red in the gate with one line per missing id`() {
        val partial = plantedCatalog("ru", """<string name="no_tasks">Нет задач</string>""")
        assertEquals("Mon", partial.get(HudMsg.WEEKDAY_MON)) // works through the fallback
        val issues = HudParity.issues(en, partial)
        val missing = issues.filter { it.startsWith("ru: missing id ") }
        assertEquals(HudMsg.entries.size - 1, missing.size, issues.toString())
        for (msg in HudMsg.entries.filter { it != HudMsg.NO_TASKS }) {
            assertTrue(issues.any { it.startsWith("ru: missing id ${msg.id} ") }, "${msg.id} not named: $issues")
        }
        redOf(partial, "missing id weekday_mon")
    }

    @Test
    fun `a catalog with no ids at all is red for every id`() {
        val empty = plantedCatalog("uk", "")
        assertEquals(HudMsg.entries.size, HudParity.issues(en, empty).count { it.contains("missing id") })
    }

    @Test
    fun `a ru plural without few or many is red`() {
        redOf(plantedCatalog("ru", secondsOf("one", "other")), "seconds lacks quantity few")
        redOf(plantedCatalog("ru", secondsOf("one", "few", "other")), "seconds lacks quantity many")
    }

    @Test
    fun `a plural quantity the language does not use is red`() {
        val uk = plantedCatalog("uk", secondsOf("one", "few", "many", "two", "other"))
        redOf(uk, "seconds has quantity two, not used by the language")
        val fr = plantedCatalog("fr", secondsOf("one", "many", "other"))
        redOf(fr, "has quantity many")
    }

    @Test
    fun `a changed placeholder type position or count is red`() {
        redOf(plantedCatalog("fr", """<string name="alarm">Alarme %1§d</string>"""), "alarm has placeholders")
        redOf(plantedCatalog("fr", """<string name="alarm">Alarme %2§s</string>"""), "alarm has placeholders")
        redOf(plantedCatalog("fr", """<string name="alarm">Alarme</string>"""), "alarm has placeholders")
    }

    @Test
    fun `an implicit percent s equals one dollar s and a literal percent is not a placeholder`() {
        assertEquals(emptyList<String>(), alarmIssues("fr", "Alarme %s"))
        assertEquals(emptyList<String>(), alarmIssues("fr", "100%% Alarme %1§s"))
    }

    @Test
    fun `a locale with no plural row is red even when every id is present`() {
        val strings = HudMsg.entries.filter { !it.plural }
        val body = strings.joinToString("") { """<string name="${it.id}">x %1§s</string>""" }
        val de = plantedCatalog("de", body + secondsOf("one", "other"))
        val issues = HudParity.issues(en, de)
        assertTrue(issues.contains("de: no plural rule row"), issues.toString())
    }

    @Test
    fun `an id that is plural in en but a plain string in the translation is red`() {
        redOf(plantedCatalog("ru", """<string name="seconds">секунды</string>"""), "different kind")
    }
}
