// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.InputStream
import java.time.DayOfWeek

private const val RU_PATH = "i18n/values-ru/strings_hud.xml"

class CatalogFallbackChainTest {
    private val loader: ClassLoader = HudCatalog::class.java.classLoader

    /** A loader that hides one resource path, as a build that does not ship that language would. */
    private fun hiding(path: String): ClassLoader =
        object : ClassLoader(loader) {
            override fun getResourceAsStream(name: String): InputStream? =
                if (name == path) null else super.getResourceAsStream(name)
        }

    @Test
    fun `a supported language whose catalog is not on the classpath loads as en`() {
        val catalog = HudCatalog.load("ru", hiding(RU_PATH))
        assertEquals("en", catalog.locale)
        assertEquals("No tasks", catalog.get(HudMsg.NO_TASKS))
        assertEquals("21 s", catalog.plural(HudMsg.SECONDS, 21))
    }

    @Test
    fun `tags of every shape reach the language catalog or en`() {
        for (tag in listOf("ru", "ru-RU", "ru_RU", "RU", "ru-Cyrl")) {
            assertEquals("ru", HudCatalog.load(tag, loader).locale, tag)
        }
        for (tag in listOf("", "-", "xx", "de", "pt-BR", "zh-Hans-CN", "../ru", "i18n/values-ru", "ru/../x", " ru")) {
            assertEquals("en", HudCatalog.load(tag, loader).locale, "'$tag'")
        }
    }

    @Test
    fun `a missing id reads the en text and a plural only in en uses the en rule`() {
        val ru = plantedCatalog("ru", """<string name="no_tasks">Нет задач</string>""")
        assertEquals("Нет задач", ru.get(HudMsg.NO_TASKS))
        assertEquals("Mon", ru.get(HudMsg.WEEKDAY_MON))
        assertEquals("Alarm 07:30", ru.get(HudMsg.ALARM, "07:30"))
        // Russian 2 is "few", English 2 is "other": the en form text is the same either way, 11 and 21 too.
        for (n in listOf(0, 1, 2, 5, 11, 12, 21, 22, 101)) {
            assertEquals(HudCatalog.load("en", loader).plural(HudMsg.SECONDS, n), ru.plural(HudMsg.SECONDS, n), "n=$n")
        }
        assertEquals(setOf("no_tasks"), ru.ids())
    }

    @Test
    fun `a plural of the language itself uses the language rule even when other ids fall back`() {
        val body =
            """<plurals name="seconds"><item quantity="one">%1§d сек.</item>""" +
                """<item quantity="few">х</item><item quantity="other">%1§d сек</item></plurals>"""
        val ru = plantedCatalog("ru", body)
        assertEquals("х", ru.plural("seconds", 3))
        assertEquals("21 сек.", ru.plural("seconds", 21))
        assertEquals("5 сек", ru.plural("seconds", 5)) // many missing -> other, a run-time safety net only
        assertEquals("Mon", ru.get(HudMsg.WEEKDAY_MON))
    }

    @Test
    fun `an unknown id still throws after the fallback and names the id`() {
        val ru = HudCatalog.load("ru", loader)
        val e = assertThrows(HudCatalogException::class.java) { ru.get("no_such_id") }
        assertTrue(e.message.orEmpty().contains("no_such_id"), e.message)
        assertThrows(HudCatalogException::class.java) { ru.plural("weekday_mon", 1) }
        assertThrows(HudCatalogException::class.java) { ru.get("seconds") }
    }

    @Test
    fun `every HudMsg id reads in en and in every test catalog without a missing id`() {
        for (tag in listOf("en", "ru", "uk", "fr")) {
            val catalog = HudCatalog.load(tag, loader)
            for (msg in HudMsg.entries) {
                val text = if (msg.plural) catalog.plural(msg, 2) else catalog.get(msg, "x")
                assertFalse(text.isBlank(), "$tag ${msg.id}")
            }
        }
    }

    @Test
    fun `a catalog on the classpath that is malformed fails the load and does not hide behind en`() {
        val broken =
            object : ClassLoader(loader) {
                override fun getResourceAsStream(name: String): InputStream? =
                    if (name == RU_PATH) {
                        val duplicate = """<string name="a">1</string><string name="a">2</string>"""
                        "<resources>$duplicate</resources>".byteInputStream()
                    } else {
                        super.getResourceAsStream(name)
                    }
            }
        assertThrows(HudCatalogException::class.java) { HudCatalog.load("ru", broken) }
        // The shipped en is unaffected by the broken ru.
        assertEquals("en", HudCatalog.load("en", broken).locale)
    }

    @Test
    fun `the shipped en catalog has the exact first-screen texts`() {
        val en = HudCatalog.load("en", loader)
        val days = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        assertEquals(days, DayOfWeek.entries.map { en.get(HudMsg.weekday(it)) })
        assertEquals("No tasks", en.get(HudMsg.NO_TASKS))
        assertEquals("Add tasks in the phone app", en.get(HudMsg.ADD_TASKS_IN_APP))
        assertEquals("Alarm 06:45", en.get(HudMsg.ALARM, "06:45"))
        assertEquals("Tmr, 09:00", en.get(HudMsg.DUE_TOMORROW, "09:00"))
        assertEquals("--", en.get(HudMsg.NO_VALUE))
    }
}
