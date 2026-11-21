// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.core.settings.FollowUpRearm
import app.hudcompanion.core.settings.SetOutcome
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** T1.461 (R16): the Even AI window reads its switches and times from the settings store, with the given defaults. */
class NativeAiTimingTest {
    private val values = mutableMapOf<String, String>()
    private val store =
        SettingsStore(
            object : SettingsStorage {
                override fun read(name: String): String? = values[name]

                override fun write(
                    name: String,
                    text: String,
                ) {
                    values[name] = text
                }
            },
            SettingsLog {},
        )

    @Test
    fun `the defaults are continue on, 20 s follow-up, re-arm after STREAM_COMPLETE with no delay, 8 s reading time`() {
        val timing = nativeAiTiming(store)
        assertEquals(true, timing.continueAfterReply)
        assertEquals(20_000L, timing.followUpSilenceMs)
        assertEquals(FollowUpRearm.AFTER_COMPLETE, timing.followUpRearm)
        assertEquals(0L, timing.rearmDelayMs)
        assertEquals(4_000L, timing.rearmFallbackMs)
        assertEquals(8_000L, timing.replyHoldMs)
        assertEquals(true, timing.windowPageBeat)
        assertEquals(NativeAiTiming(), timing, "the code defaults equal the setting defaults")
    }

    @Test
    fun `each setting reaches the window timing`() {
        store.set(SettingKeys.VOICE_CONTINUE_AFTER_REPLY, false)
        store.set(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S, 30)
        store.set(SettingKeys.VOICE_REPLY_HOLD_S, 12)
        store.set(SettingKeys.LINK_NATIVE_AI_PAGE_BEAT, false)
        store.set(SettingKeys.VOICE_FOLLOW_UP_REARM, FollowUpRearm.ON_WORDS)
        store.set(SettingKeys.VOICE_FOLLOW_UP_REARM_DELAY_MS, 1_500)
        store.set(SettingKeys.VOICE_PHRASE_MIN_WORDS, 3)
        store.set(SettingKeys.VOICE_PHRASE_MIN_CHARS, 5)
        store.set(SettingKeys.VOICE_STT_KEEPALIVE_MS, 5_000)
        val timing = nativeAiTiming(store)
        val expected =
            NativeAiTiming(
                continueAfterReply = false,
                followUpSilenceMs = 30_000,
                replyHoldMs = 12_000,
                windowPageBeat = false,
                followUpRearm = FollowUpRearm.ON_WORDS,
                rearmDelayMs = 1_500,
                phraseMinWords = 3,
                phraseMinChars = 5,
                sttKeepaliveMs = 5_000,
            )
        assertEquals(expected, timing)
    }

    @Test
    fun `the follow-up silence takes 0 as Never and keeps 5 to 30 s, outside 0 to 3600 it clamps`() {
        assertEquals(2, nativeAiTiming(store).phraseMinWords)
        assertEquals(2, nativeAiTiming(store).phraseMinChars)
        assertEquals(10_000L, nativeAiTiming(store).sttKeepaliveMs)
        listOf(0, 5, 10, 15, 20, 25, 30, 3_600).forEach {
            assertEquals(SetOutcome.STORED, store.set(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S, it), "$it")
            assertEquals(it * 1_000L, nativeAiTiming(store).followUpSilenceMs, "$it")
        }
        assertEquals(SetOutcome.CLAMPED, store.setText("voice.follow_up_silence_s", "-1"))
        assertEquals(0L, nativeAiTiming(store).followUpSilenceMs)
        assertEquals(SetOutcome.CLAMPED, store.setText("voice.follow_up_silence_s", "3601"))
        assertEquals(3_600_000L, nativeAiTiming(store).followUpSilenceMs)
        assertEquals(SetOutcome.CLAMPED, store.setText("voice.stt_keepalive_ms", "20000"))
        assertEquals(19_000L, nativeAiTiming(store).sttKeepaliveMs, "a keepalive must stay under the 20 s bound")
    }
}
