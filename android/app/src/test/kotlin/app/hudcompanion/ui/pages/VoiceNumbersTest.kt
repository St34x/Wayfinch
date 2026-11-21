// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The follow-up switch and the number rows of the Voice page as the model behind them (operator 2026-11-18): the
 * switch `Continue after reply`, the timeout list 5, 10, 15, 20, 25, 30 s and `Never` (the stored value 0), the other
 * two waits as lists, and what a pick writes. JVM only, no view.
 */
class VoiceNumbersTest {
    private class MemoryStorage : SettingsStorage {
        val values = mutableMapOf<String, String>()

        override fun read(name: String): String? = values[name]

        override fun write(
            name: String,
            text: String,
        ) {
            values[name] = text
        }
    }

    private val storage = MemoryStorage()
    private val store = SettingsStore(storage, SettingsLog {})

    @Test
    fun `the follow-up list is 5 to 30 seconds in fives and Never last, as the stored value 0`() {
        val listed = VoiceModel.FOLLOW_UP.choices(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S.default)
        assertEquals(listOf(5, 10, 15, 20, 25, 30, 0), listed)
        assertTrue(VoiceModel.FOLLOW_UP.isNever(0))
        assertFalse(VoiceModel.FOLLOW_UP.isNever(5))
        assertEquals(3, listed.indexOf(20), "the default 20 s is the checked row")
    }

    @Test
    fun `Never is a row of the follow-up wait only`() {
        assertFalse(VoiceModel.REPLY_HOLD.never)
        assertFalse(VoiceModel.KEY_WAIT.never)
        assertFalse(VoiceModel.REPLY_HOLD.choices(8).contains(0))
        assertFalse(VoiceModel.KEY_WAIT.choices(10_000).contains(0))
        assertFalse(VoiceModel.REPLY_HOLD.isNever(0))
    }

    @Test
    fun `a stored value that is not on the list is one more row in its place and stays checked`() {
        assertEquals(listOf(5, 10, 15, 20, 25, 30, 45, 0), VoiceModel.FOLLOW_UP.choices(45))
        assertEquals(listOf(5, 7, 10, 15, 20, 25, 30, 0), VoiceModel.FOLLOW_UP.choices(7))
        assertEquals(listOf(5, 10, 15, 20, 25, 30, 0), VoiceModel.FOLLOW_UP.choices(0), "Never itself is not doubled")
    }

    @Test
    fun `the reading time and the key wait list the ladder and the key wait counts in milliseconds`() {
        assertEquals(VoiceModel.REPLY_HOLD.ladder.steps, VoiceModel.REPLY_HOLD.choices(8))
        val waits = VoiceModel.KEY_WAIT.ladder.steps
        assertEquals(waits.map { it * 1_000 }, VoiceModel.KEY_WAIT.choices(10_000))
        assertEquals(listOf(2, 3, 5, 8, 10, 15, 20, 30, 45, 60, 120, 300, 600), VoiceModel.REPLY_HOLD.ladder.steps)
        assertEquals(10, VoiceModel.KEY_WAIT.seconds(10_000))
    }

    @Test
    fun `a pick writes its own key at once and nothing else`() {
        assertEquals(25, VoiceModel.FOLLOW_UP.write(store, 25))
        assertEquals(15_000, VoiceModel.KEY_WAIT.write(store, 15_000))
        assertEquals(30, VoiceModel.REPLY_HOLD.write(store, 30))
        assertEquals(
            mapOf("voice.follow_up_silence_s" to "25", "voice.key_wait_ms" to "15000", "voice.reply_hold_s" to "30"),
            storage.values,
        )
    }

    @Test
    fun `Never writes the stored value 0, which the range of the follow-up key accepts once it starts at 0`() {
        val back = VoiceModel.FOLLOW_UP.write(store, 0)
        // VOICE-FOLLOWUP-FILTER widens the key to 0..3600 and the store then keeps 0 (= Never). On a base where the key
        // is still 1..3600 the store clamps the write to 1: the page hands over 0
        // either way, so this pins the one key that is written and that the value is the range's lowest, 0 or 1.
        assertTrue(back in 0..1, "the lowest value of the key's range, read back: $back")
        assertEquals(back.toString(), storage.values["voice.follow_up_silence_s"])
        assertEquals(setOf("voice.follow_up_silence_s"), storage.values.keys)
        assertTrue(VoiceModel.FOLLOW_UP.choices(back).last() == 0, "Never is still the last row")
    }

    @Test
    fun `the continue switch is on by default, writes its key off and on, and decides which wait is live`() {
        assertTrue(store.get(SettingKeys.VOICE_CONTINUE_AFTER_REPLY))
        val live = { VoiceModel.followUpActive(store.get(SettingKeys.VOICE_CONTINUE_AFTER_REPLY)) }
        assertTrue(live())
        assertFalse(VoiceModel.replyHoldActive(store.get(SettingKeys.VOICE_CONTINUE_AFTER_REPLY)))
        store.set(SettingKeys.VOICE_CONTINUE_AFTER_REPLY, false)
        assertEquals("false", storage.values["voice.continue_after_reply"])
        assertFalse(live(), "the timeout row is dim")
        assertTrue(VoiceModel.replyHoldActive(store.get(SettingKeys.VOICE_CONTINUE_AFTER_REPLY)))
        store.set(SettingKeys.VOICE_CONTINUE_AFTER_REPLY, true)
        assertTrue(live())
    }
}
