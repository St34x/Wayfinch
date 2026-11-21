// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.opentest4j.AssertionFailedError

class HudParityTest {
    private val en = HudCatalog.load("en", HudParityTest::class.java.classLoader)

    @Test
    fun `the test catalogs and en pass the parity gate`() {
        val locales = listOf("en", "ru", "uk", "fr")
        val issues = locales.flatMap { HudParity.issues(en, HudCatalog.load(it)) }
        assertTrue(issues.isEmpty(), issues.joinToString("\n"))
    }

    @Test
    fun `an id missing in a planted locale falls back to en and the parity gate fails`() {
        val ru = plantedCatalog("ru", """<string name="no_tasks">Нет задач</string>""")
        assertEquals("Нет задач", ru.get(HudMsg.NO_TASKS))
        assertEquals("Add tasks in the phone app", ru.get(HudMsg.ADD_TASKS_IN_APP))
        assertEquals("Mon", ru.get(HudMsg.WEEKDAY_MON))
        val failure = assertThrows<AssertionFailedError> { assertParity(en, ru) }
        assertTrue(failure.message.orEmpty().contains("ru: missing id add_tasks_in_app"), failure.message)
        assertTrue(failure.message.orEmpty().contains("ru: missing id seconds"), failure.message)
    }

    @Test
    fun `the parity gate names a dropped placeholder an extra id and a kind change`() {
        val ru =
            plantedCatalog(
                "ru",
                """<string name="alarm">Будильник</string>
                   <string name="due_tomorrow">Завтра, %1§s %2§s</string>
                   <string name="seconds">секунды</string>
                   <string name="extra">x</string>""",
            )
        val issues = HudParity.issues(en, ru)
        assertTrue(issues.contains("ru: alarm has placeholders [], the source has [1\$s]"), issues.toString())
        assertTrue(issues.any { it.startsWith("ru: due_tomorrow has placeholders [1\$s, 2\$s]") }, issues.toString())
        assertTrue(issues.contains("ru: seconds is a different kind of entry than in the source"), issues.toString())
        assertTrue(issues.contains("ru: id extra is not in en"), issues.toString())
    }

    @Test
    fun `the parity gate names a missing plural quantity`() {
        val issues = HudParity.issues(en, plantedCatalog("ru", secondsXml("%1§d с", "%1§d с")))
        assertTrue(issues.contains("ru: seconds lacks quantity few"), issues.toString())
        assertTrue(issues.contains("ru: seconds lacks quantity many"), issues.toString())
    }

    @Test
    fun `a locale with no plural row is reported`() {
        val de = plantedCatalog("de", """<string name="no_tasks">Keine Aufgaben</string>""")
        assertTrue(HudParity.issues(en, de).contains("de: no plural rule row"))
    }

    @Test
    fun `a plural form may leave the number out but not add a placeholder`() {
        val ok = plantedCatalog("fr", secondsXml("une", "%1§d"))
        assertTrue(HudParity.issues(en, ok).none { it.contains("seconds") })
        val bad = plantedCatalog("fr", secondsXml("%2§d", "%1§d"))
        assertTrue(HudParity.issues(en, bad).any { it.startsWith("fr: seconds/one has placeholders") })
    }
}
