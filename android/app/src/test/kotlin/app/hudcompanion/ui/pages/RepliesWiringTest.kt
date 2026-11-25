// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Where the `Replies` row sits and what it may touch (spec reply-channel section 6): directly below Voice in the
 * Assistant section, a bound value row of the kit, reaching the link only through the weather lane's one build-type
 * seam, its sheet the kit's choices form fed by the model, its two words resources. Source checks in the style of
 * `NotificationsPageWiringTest`.
 */
class RepliesWiringTest {
    private val pages = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages")
    private val settings = File(pages, "SettingsPage.kt").readText()
    private val row = File(pages, "RepliesRow.kt").readText()
    private val sheet = File(pages, "RepliesSheet.kt").readText()

    @Test
    fun `the Replies row stands directly below Voice in the Assistant section as a bound value row`() {
        val voice = settings.indexOf("listOf(page(R.string.app_settings_voice, PageId.VOICE)) + RepliesRow.build(")
        val header = settings.indexOf("header = context.getString(R.string.app_settings_section_assistant)")
        assertTrue(voice in 0 until header, "the Replies row follows the Voice row in the Assistant section")
        assertEquals(1, Regex("RepliesRow\\.build\\(").findAll(settings).count(), "one Replies row")
        assertTrue("KitSettingRow(context, style, spec)" in row, "a kit setting row")
        assertTrue("SettingRowForm.Value<String>(" in row, "the value form, as the Notifications row")
        assertTrue("SettingBinding.live(" in row, "a live binding: the value is the link's, not a stored setting")
        assertTrue("row.isEnabled = false" in row && "row.isEnabled = model.live" in row, "disabled until live")
    }

    @Test
    fun `the row reaches the link through the weather lane's seam and names no link owner`() {
        assertTrue("WeatherLinks.of(app)()?.replyChannel?.asReplies()" in row)
        for (word in listOf("LinkEntry", "ChatEntry", "HermesLink(", "SettingKeys", "SharedPreferences")) {
            assertFalse(word in row, "RepliesRow.kt names the link owner or stores the choice: $word")
        }
        val main = row.indexOf("find = {")
        assertTrue(main > 0, "the link is looked up inside the model's find, off the main thread")
        assertTrue("withContext(io) { find() }" in row)
    }

    @Test
    fun `the sheet is the kit choices form fed by the model and the words are resources`() {
        val spec = "KitSheet(" in sheet && "KitSheetSpec(" in sheet && "KitSheetChoices(" in sheet
        assertTrue(spec, "it is a choices spec for the kit sheet")
        assertTrue("model.choices()" in sheet && "model.selected()" in sheet && "model.pick(" in sheet)
        for (word in listOf("Dialog(", "GradientDrawable", "setGravity", "ListRow", "ScreenCapture")) {
            assertFalse(word in sheet, "RepliesSheet.kt builds window or row code itself: $word")
        }
        for (source in listOf(row, sheet)) {
            assertFalse("\"Replies\"" in source || "\"App\"" in source, "a word of the screen is a resource")
        }
        val strings = File(androidRoot, "app/src/main/res/values/strings_replies.xml").readText()
        assertTrue("name=\"app_replies_title\">Replies<" in strings)
        assertTrue("name=\"app_replies_app\">App<" in strings)
    }
}
