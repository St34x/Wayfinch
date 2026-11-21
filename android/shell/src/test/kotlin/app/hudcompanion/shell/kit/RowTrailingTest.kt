// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** DS-12: a list row carries ONE data trailing (none, chevron, value, switch, action, check); `SwitchRow` is gone. */
class RowTrailingTest {
    private val words = { on: Boolean -> if (on) "On" else "Off" }
    private val action = KitAction(KitButtonSpec("Done", KitButtonStyle.TEXT, inContainer = true)) {}
    private val every: List<RowTrailing> =
        listOf(
            RowTrailing.None,
            RowTrailing.Chevron,
            RowTrailing.Value("09:30"),
            RowTrailing.Switch(),
            RowTrailing.Action(action),
            RowTrailing.Check(),
        )

    private fun kind(trailing: RowTrailing): String =
        when (trailing) { // exhaustive: a seventh kind does not compile until it is named here
            RowTrailing.None -> "none"

            RowTrailing.Chevron -> "chevron"

            is RowTrailing.Value -> "value"

            is RowTrailing.Switch -> "switch"

            is RowTrailing.Action -> "action"

            is RowTrailing.Check -> "check"
        }

    private fun source(path: String): String {
        val up = generateSequence(File("").absoluteFile) { it.parentFile }
        val root = up.first { File(it, "app/src/main").isDirectory }
        return File(root, path).readText()
    }

    @Test
    fun `a row trailing is one of exactly six kinds`() {
        assertEquals(listOf("none", "chevron", "value", "switch", "action", "check"), every.map { kind(it) })
    }

    @Test
    fun `a row with no trailing given has none`() {
        assertEquals(RowTrailing.None, RowContent("Title").trailing)
    }

    @Test
    fun `only a chevron or a value that opens something draws a chevron`() {
        assertEquals(listOf(false, true, false, false, false, false), every.map { it.showsChevron() })
        assertTrue(RowTrailing.Value("On", chevron = true).showsChevron())
    }

    @Test
    fun `a switch row shows the state words as its summary line, so it is a two line row`() {
        val content = RowContent("Link", trailing = RowTrailing.Switch())
        assertEquals("Off", content.shownSummary(on = false, words = words))
        assertEquals("On", content.shownSummary(on = true, words = words))
        assertEquals(72, KitGeometry.rowMinHeightDp(content.shownSummary(false, words) != null))
    }

    @Test
    fun `a switch gives its own summary words before the default ones`() {
        val own = { on: Boolean -> if (on) "Auto" else "Manual" }
        val content = RowContent("Brightness", trailing = RowTrailing.Switch(summaryFor = own))
        assertEquals("Manual", content.shownSummary(on = false, words = words))
        assertEquals("Auto", content.shownSummary(on = true, words = words))
    }

    @Test
    fun `a row keeps its own summary and the other kinds add none`() {
        assertEquals("note", RowContent("Alarm", "note", trailing = RowTrailing.Switch()).shownSummary(true, words))
        every.filterNot { it is RowTrailing.Switch }.forEach {
            assertNull(RowContent("Row", trailing = it).shownSummary(true, words), kind(it))
        }
        assertEquals(56, KitGeometry.rowMinHeightDp(RowContent("Row").shownSummary(false, words) != null))
    }

    @Test
    fun `the switch of a row starts in the state its trailing names`() {
        assertFalse(RowTrailing.Switch().checked)
        assertTrue(RowTrailing.Switch(checked = true).checked)
    }

    @Test
    fun `SwitchRow no longer exists in the kit`() {
        assertThrows(ClassNotFoundException::class.java) { Class.forName("app.hudcompanion.shell.kit.SwitchRow") }
    }

    @Test
    fun `no source of the app names SwitchRow and the settings switches are row trailings`() {
        // SET-1: the switches left SettingsPage; they are KitSettingRow toggles (DS-SET-1) in SettingsRows, DisplayPage
        val pages = listOf("SettingsPage", "SettingsRows", "DisplayPage", "BackgroundPage")
        val switchRow = Regex("""\bSwitchRow\(""")
        pages.forEach {
            assertFalse(switchRow.containsMatchIn(source("app/src/main/kotlin/app/hudcompanion/ui/pages/$it.kt")), it)
        }
        val toggle = Regex("""SettingRowForm\.Toggle\(""")
        assertEquals(1, toggle.findAll(source("app/src/main/kotlin/app/hudcompanion/ui/pages/SettingsRows.kt")).count())
        assertEquals(1, toggle.findAll(source("app/src/main/kotlin/app/hudcompanion/ui/pages/DisplayPage.kt")).count())
        assertFalse(source("app/src/main/kotlin/app/hudcompanion/ui/pages/SettingsPage.kt").contains("RowSwitch("))
        assertFalse(source("app/src/debug/kotlin/app/hudcompanion/debug/KitGalleryActivity.kt").contains("SwitchRow("))
    }

    @Test
    fun `the to-do row builds its Done button as the action trailing`() {
        val todo = source("app/src/main/kotlin/app/hudcompanion/ui/todo/TodoRowView.kt")
        assertTrue(todo.contains("RowTrailing.Action("))
        assertFalse(todo.contains("addTrailing"))
    }

    @Test
    fun `the weather rows keep their chevron as a row trailing`() {
        val about = source("app/src/main/kotlin/app/hudcompanion/ui/pages/AboutPage.kt")
        assertTrue(about.substringAfter("private fun weatherRow").contains("RowTrailing.Value("))
        assertTrue(about.substringAfter("private fun weatherRow").contains("chevron = true"))
        val weather = source("app/src/main/kotlin/app/hudcompanion/ui/pages/WeatherUnitsPage.kt")
        val location = weather.substringAfter("private fun locationRow")
        assertTrue(location.contains("RowTrailing.Value(word(), chevron = true)"))
    }

    @Test
    fun `the debug About row stays a plain text row`() {
        val about = source("app/src/debug/kotlin/app/hudcompanion/debug/AboutActivity.kt")
        assertFalse(about.contains("RowTrailing"))
        assertFalse(about.contains("ListRow"))
    }
}
