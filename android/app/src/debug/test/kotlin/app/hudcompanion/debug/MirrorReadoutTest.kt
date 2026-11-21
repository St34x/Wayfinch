// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.state.AiPart
import app.hudcompanion.state.GlassesMirror
import app.hudcompanion.state.GlassesMirrorInput
import app.hudcompanion.state.GlassesMirrorInput.AiPhase
import app.hudcompanion.state.GlassesMirrorInput.AiText
import app.hudcompanion.state.GlassesMirrorInput.Battery
import app.hudcompanion.state.GlassesMirrorInput.Link
import app.hudcompanion.state.GlassesMirrorInput.ScreenTaken
import app.hudcompanion.state.GlassesMirrorInput.WidgetsSent
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.MirrorAiPhase
import app.hudcompanion.state.reduceMirror
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * GS-4, the compact read-out of the glasses mirror on the About screen ([mirrorReadout], [render]): field, value or
 * UNKNOWN, source and age, with no `android.*` type. Agent text never shows (the Even AI row names lengths only).
 */
class MirrorReadoutTest {
    private val words = MirrorWords("%1\$s: %2\$s (%3\$s, %4\$s)", "UNKNOWN", "never set") { "$it s ago" }

    private fun mirror(vararg inputs: GlassesMirrorInput): GlassesMirror = inputs.fold(GlassesMirror(), ::reduceMirror)

    private fun lines(
        mirror: GlassesMirror,
        nowMs: Long,
    ): Map<String, String> = mirrorReadout(mirror, nowMs).associate { it.field to it.render(words) }

    @Test
    fun `nothing reported - every value is UNKNOWN and never set, the AI row is IDLE`() {
        val rows = mirrorReadout(GlassesMirror(), NOW)
        val fields = listOf("displayActive", "screen", "ourPage", "ai", "battery", "charging", "link", "widgets")
        assertEquals(fields, rows.map { it.field })
        rows.filter { it.field != "ai" }.forEach { row ->
            assertNull(row.value, "${row.field}: UNKNOWN")
            assertNull(row.ageMs, "${row.field}: never set")
        }
        assertEquals("battery: UNKNOWN (Battery, never set)", lines(GlassesMirror(), NOW)["battery"])
        assertEquals("displayActive: UNKNOWN (derived, never set)", lines(GlassesMirror(), NOW)["displayActive"])
        assertEquals("IDLE asked=0 answer=0", rows.single { it.field == "ai" }.value)
    }

    @Test
    fun `a reported value shows with its source and its age in seconds`() {
        val known = mirror(Link(GlassesState.G5_CONNECTED, null, 1_000), Battery(85, true, 2_000))
        val text = lines(known, NOW)
        assertEquals("battery: 85 (Battery, 5 s ago)", text["battery"])
        assertEquals("charging: true (Battery, 5 s ago)", text["charging"])
        assertEquals("link: G5_CONNECTED (Link, 6 s ago)", text["link"])
    }

    @Test
    fun `the display row names the rule that decided and dates it by that field`() {
        val page = GlassesPicture.textWall("page")
        val shown = mirror(Link(GlassesState.G5_CONNECTED, null, 1_000), ScreenTaken(page, 3_000))
        assertEquals("displayActive: true (derived OUR_PAGE, 4 s ago)", lines(shown, NOW)["displayActive"])
        assertEquals("ourPage: texts=1 images=0 (ScreenTaken, 4 s ago)", lines(shown, NOW)["ourPage"])
    }

    @Test
    fun `agent text never shows - the AI row names lengths only, widget texts are ours and show`() {
        val talk =
            mirror(
                Link(GlassesState.G5_CONNECTED, null, 1_000),
                AiPhase(MirrorAiPhase.ANSWERING, 2_000),
                AiText(AiPart.ASKED, "secret question", 2_000),
                AiText(AiPart.ANSWER, "secret answer", 2_000),
                WidgetsSent(listOf("Wayfinch widget OK", "100% fine"), 4_000),
            )
        val all = mirrorReadout(talk, NOW).joinToString("\n") { it.render(words) }
        assertFalse("secret" in all, all)
        assertTrue("ai: ANSWERING asked=15 answer=13 (AiPhase/AiText, 5 s ago)" in all, all)
        assertTrue("widgets: Wayfinch widget OK | 100% fine (WidgetsSent, 3 s ago)" in all, "a % stays text: $all")
    }

    @Test
    fun `planted - a read-out that printed the raw AI text would be caught by the same check`() {
        val talk = mirror(AiPhase(MirrorAiPhase.LISTENING, 1), AiText(AiPart.ASKED, "secret question", 1))
        val leaky = mirrorReadout(talk, NOW).map { if (it.field == "ai") it.copy(value = talk.ai.asked) else it }
        assertTrue(leaky.joinToString { it.render(words) }.contains("secret"), "the check sees the leak")
    }

    private companion object {
        const val NOW = 7_000L
    }
}
