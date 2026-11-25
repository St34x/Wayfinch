// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.conversation.DictationNotice
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The composer's mic look (spec assistant-chat 15, operator 2026-11-21 20:02 / 20:04): idle outline, listening filled
 * in the accent with the pulse (static when animations are off), refused in red with one short line, an error as one
 * short line with the mic back to idle, the glasses holding the voice as the dim mic (its one short line only after his
 * tap), dim and dead without a link or on a read-only lane, and the accessible names. What no JVM rig can mount (the
 * views) is pinned in the source.
 */
class AssistantMicLookTest {
    private fun look(
        listening: Boolean = false,
        notice: DictationNotice = DictationNotice.NONE,
        ready: Boolean = true,
        animate: Boolean = true,
    ) = micLook(listening, notice, ready, animate)

    @Test
    fun `idle is the outline glyph in the icon tint with no line and the name Speak a message`() {
        assertEquals(MicLook(false, MicInk.ICON, false, 0, R.string.app_assistant_mic, false), look())
    }

    @Test
    fun `listening is the filled glyph in the accent with the pulse and no line, named Stop listening`() {
        val on = look(listening = true)
        assertEquals(MicLook(true, MicInk.ACCENT, false, 0, R.string.app_assistant_mic_stop, true), on)
    }

    @Test
    fun `with animations removed listening is the static filled glyph`() {
        val still = look(listening = true, animate = false)
        assertTrue(still.filled)
        assertFalse(still.pulse)
    }

    @Test
    fun `a refused permission is the red outline mic with the one line Microphone not allowed`() {
        val refused = look(notice = DictationNotice.DENIED)
        val line = R.string.app_assistant_mic_denied
        val red = MicLook(false, MicInk.CRITICAL, false, line, R.string.app_assistant_mic, false)
        assertEquals(red, refused)
    }

    @Test
    fun `an error or the glasses holding the voice is one short line and the mic back to idle`() {
        val error = look(notice = DictationNotice.UNAVAILABLE)
        assertEquals(R.string.app_assistant_voice_unavailable, error.line)
        assertEquals(MicInk.ICON, error.ink)
        assertFalse(error.filled)
        val busy = look(notice = DictationNotice.BUSY)
        assertEquals(R.string.app_assistant_voice_busy, busy.line)
        assertEquals(MicInk.ICON, busy.ink)
    }

    @Test
    fun `a refused speech service is its own short line from a string resource and the mic back to idle`() {
        val refused = look(notice = DictationNotice.REFUSED)
        assertEquals(R.string.app_assistant_voice_refused, refused.line)
        assertEquals(MicInk.ICON, refused.ink)
        assertFalse(refused.filled)
        assertFalse(refused.dim, "an error line keeps the mic at full strength")
        val xml = File(androidRoot, "app/src/main/res/values/strings_assistant.xml").readText()
        val words = "Speech service refused the connection"
        assertTrue(xml.contains("<string name=\"app_assistant_voice_refused\">$words</string>"))
    }

    @Test
    fun `without a welcomed link or on a read-only lane the mic is dim and nothing else changes`() {
        val dead = look(ready = false)
        assertTrue(dead.dim)
        assertEquals(look().copy(dim = true), dead)
    }

    @Test
    fun `while the glasses hold the voice the mic is dim with no line, and his tap adds only the one short line`() {
        val held = look(notice = DictationNotice.HELD)
        assertEquals(look().copy(dim = true), held, "the idle outline mic at the disabled opacity, no line")
        val tapped = look(notice = DictationNotice.BUSY)
        assertTrue(tapped.dim, "still dim while the glasses hold it")
        assertEquals(R.string.app_assistant_voice_busy, tapped.line)
        assertEquals(MicInk.ICON, tapped.ink)
        assertFalse(look(notice = DictationNotice.UNAVAILABLE).dim, "an error line keeps the mic at full strength")
        val code = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages/AssistantComposer.kt").readText()
        assertTrue(code.contains("mic.isEnabled = look.filled || ready"), "the dim held mic still takes his tap")
    }

    @Test
    fun `the strings say exactly the operator's words`() {
        val xml = File(androidRoot, "app/src/main/res/values/strings_assistant.xml").readText()
        val want =
            mapOf(
                "app_assistant_mic" to "Speak a message",
                "app_assistant_mic_stop" to "Stop listening",
                "app_assistant_mic_denied" to "Microphone not allowed",
                "app_assistant_voice_unavailable" to "Voice input not available",
                "app_assistant_voice_busy" to "Voice is in use on the glasses",
                "app_assistant_listening" to "Listening",
                "app_assistant_stopped" to "Stopped",
            )
        want.forEach { (key, words) -> assertTrue(xml.contains("<string name=\"$key\">$words</string>"), key) }
    }

    @Test
    fun `the mic sits left of Send inside the field and pulses on the platform's medium animation time`() {
        val code = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages/AssistantComposer.kt").readText()
        val micAt = code.indexOf("trailing.addView(mic,")
        val sendAt = code.indexOf("trailing.addView(send,")
        assertTrue(micAt in 0 until sendAt, "mic before Send in the field's trailing slot")
        assertTrue(code.contains("entry.trailing = trailing"))
        assertTrue(code.contains("android.R.integer.config_mediumAnimTime"))
        assertTrue(code.contains("ValueAnimator.areAnimatorsEnabled()"))
        assertTrue(code.contains("send.accessibilityTraversalAfter = mic.id"))
        assertTrue(code.contains("mic.accessibilityTraversalAfter = chip.id"))
        assertTrue(code.contains("entry.active = look.filled"))
    }
}
