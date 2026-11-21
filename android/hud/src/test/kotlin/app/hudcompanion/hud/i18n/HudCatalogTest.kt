// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.URL
import java.net.URLClassLoader
import java.time.DayOfWeek

class HudCatalogTest {
    private val loader: ClassLoader = HudCatalogTest::class.java.classLoader
    private val en = HudCatalog.load("en", loader)

    @Test
    fun `every HudMsg id exists in en with its kind and en has no other id`() {
        assertEquals(HudMsg.entries.map { it.id }.toSet(), en.ids())
        for (msg in HudMsg.entries) {
            if (msg.plural) en.plural(msg, 1) else en.get(msg, "12:30")
        }
    }

    @Test
    fun `en texts of the first screens`() {
        assertEquals("No tasks", en.get(HudMsg.NO_TASKS))
        assertEquals("Add tasks in the phone app", en.get(HudMsg.ADD_TASKS_IN_APP))
        assertEquals("Alarm 07:30", en.get(HudMsg.ALARM, "07:30"))
        assertEquals("Tmr, 09:30", en.get(HudMsg.DUE_TOMORROW, "09:30"))
        assertEquals("--", en.get(HudMsg.NO_VALUE))
        val days = DayOfWeek.entries.map { en.get(HudMsg.weekday(it)) }
        assertEquals(listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"), days)
    }

    @Test
    fun `seconds plural uses the one form for 1 and the other form for the rest`() {
        assertEquals("1 s", en.plural("seconds", 1))
        assertEquals("2 s", en.plural("seconds", 2))
        assertEquals("0 s", en.plural(HudMsg.SECONDS, 0))
    }

    @Test
    fun `ru uk and fr test catalogs pick their own plural forms`() {
        val ru = HudCatalog.load("ru", loader)
        val uk = HudCatalog.load("uk-UA", loader)
        val fr = HudCatalog.load("fr", loader)
        assertEquals(listOf("ru", "uk", "fr"), listOf(ru, uk, fr).map { it.locale })
        val expected =
            mapOf(
                1 to "1 секунда",
                2 to "2 секунды",
                5 to "5 секунд",
                11 to "11 секунд",
                21 to "21 секунда",
                22 to "22 секунды",
                112 to "112 секунд",
            )
        for ((n, text) in expected) assertEquals(text, ru.plural("seconds", n))
        assertEquals("3 секунди", uk.plural("seconds", 3))
        assertEquals("0 seconde", fr.plural("seconds", 0))
        assertEquals("2 secondes", fr.plural("seconds", 2))
        assertEquals("Нет задач", ru.get(HudMsg.NO_TASKS))
        assertEquals("Будильник 07:30", ru.get(HudMsg.ALARM, "07:30"))
    }

    @Test
    fun `a language without a catalog or a plural row loads as en`() {
        assertEquals("en", HudCatalog.load("de", loader).locale)
        assertEquals("en", HudCatalog.load("zh-CN", loader).locale)
        assertEquals("ru", HudCatalog.load("ru-RU", loader).locale)
        assertEquals("No tasks", HudCatalog.load("de-DE", loader).get(HudMsg.NO_TASKS))
    }

    @Test
    fun `a plural read from the en fallback uses the en rule`() {
        val ru = plantedCatalog("ru", """<string name="no_tasks">Нет задач</string>""")
        assertEquals("21 s", ru.plural("seconds", 21))
        assertEquals("1 s", ru.plural("seconds", 1))
    }

    @Test
    fun `wrong use throws with the id`() {
        val unknown = assertThrows<HudCatalogException> { en.get("nope") }
        assertTrue(unknown.message.orEmpty().contains("'nope'"), unknown.message)
        val kind = assertThrows<HudCatalogException> { en.get("seconds") }
        assertTrue(kind.message.orEmpty().contains("plural"), kind.message)
        assertThrows<HudCatalogException> { en.plural("no_tasks", 1) }
        assertThrows<HudCatalogException> { en.get(HudMsg.ALARM) }
        val number = plantedCatalog("fr", """<string name="alarm">%1§d</string>""")
        assertThrows<HudCatalogException> { number.get("alarm", "x") }
    }

    @Test
    fun `positional arguments and a literal percent`() {
        val fr = plantedCatalog("fr", """<string name="alarm">%2§s puis %1§s, 100%%</string>""")
        assertEquals("b puis a, 100%", fr.get("alarm", "a", "b"))
    }

    @Test
    fun `a missing en resource is an error`() {
        val empty = URLClassLoader(emptyArray<URL>(), null)
        assertThrows<HudCatalogException> { HudCatalog.load("en", empty) }
    }
}
