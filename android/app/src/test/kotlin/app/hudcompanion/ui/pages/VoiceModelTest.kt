// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.core.settings.SettingKeys
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What the Voice page decides without a view: its number settings and when a wait is live. */
class VoiceModelTest {
    @Test
    fun `each number setting is on its own key and its default is a stop of the ladder`() {
        val all = listOf(VoiceModel.FOLLOW_UP, VoiceModel.REPLY_HOLD, VoiceModel.KEY_WAIT)
        assertEquals(
            listOf("voice.follow_up_silence_s", "voice.reply_hold_s", "voice.key_wait_ms"),
            all.map { it.key.name },
        )
        all.forEach { s ->
            val shown = s.seconds(s.key.default)
            assertTrue(shown in s.ladder.steps, "${s.key.name} default $shown s is not a stop")
        }
        assertEquals(20, VoiceModel.FOLLOW_UP.seconds(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S.default))
        assertEquals(8, VoiceModel.REPLY_HOLD.seconds(SettingKeys.VOICE_REPLY_HOLD_S.default))
        assertEquals(10, VoiceModel.KEY_WAIT.seconds(SettingKeys.VOICE_KEY_WAIT_MS.default))
    }

    @Test
    fun `the key wait is stored in milliseconds and shown in seconds, the others as they are`() {
        assertEquals(1_000, VoiceModel.KEY_WAIT.perSecond)
        assertEquals(15_000, VoiceModel.KEY_WAIT.withSeconds(15))
        assertEquals(15, VoiceModel.KEY_WAIT.seconds(15_000))
        assertEquals(30, VoiceModel.FOLLOW_UP.withSeconds(30))
        assertEquals(30, VoiceModel.REPLY_HOLD.seconds(30))
    }

    @Test
    fun `no stop of the ladder is outside what the keys accept`() {
        val stops = VoiceModel.FOLLOW_UP.ladder.steps
        stops.forEach { assertTrue(it in 1..3_600, "$it s") }
        val waits = VoiceModel.KEY_WAIT.ladder.steps
        assertEquals(2, waits.first())
    }

    @Test
    fun `the silence wait is live while the window stays open and the reading time while it does not`() {
        assertTrue(VoiceModel.followUpActive(true))
        assertFalse(VoiceModel.replyHoldActive(true))
        assertFalse(VoiceModel.followUpActive(false))
        assertTrue(VoiceModel.replyHoldActive(false))
    }
}
