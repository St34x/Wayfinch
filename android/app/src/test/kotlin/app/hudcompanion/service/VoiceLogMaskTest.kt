// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** T1.458, B-75: the voice chain's trace lines lose every text, key and token before they reach the log file. */
class VoiceLogMaskTest {
    @Test
    fun `text, transcript, answer, token, key, secret, words and question values are dropped whole`() {
        val line =
            "voice: probe text=hello transcript=который answer=42-is-it token=tk_live_abc KEY=k1 secret=s " +
                "words=w question=q bytes=12 code=not_configured"
        val safe = JsonLine.safeText(line)
        assertEquals("voice: probe bytes=12 code=not_configured", safe)
        for (leak in listOf("hello", "который", "42-is-it", "tk_live_abc", "k1", "=s", "=w", "=q")) {
            assertFalse(leak in safe, "$leak in $safe")
        }
    }

    @Test
    fun `the real voice lines keep their counters, and an address keeps its last three bytes`() {
        val lines =
            listOf(
                "voice: key renewal=false ok=true ms=40",
                "voice: key_refused renewal=false code=cap_reached",
                "nativeai: enter sent=true magic=42 ms=0",
                "nativeai: ask bytes=21 chunks=1 sent=true",
                "nativeai: error prompt=7",
                "nativeai: error prompt=8 cause=IllegalStateException",
                "chat: record_failed type=IllegalStateException",
                "speech: stt_close code=1000 failure=none",
                "voice: fillers langs=ru,uk,en,fr table_words=18",
                "voice: fillers removed=3",
            )
        for (line in lines) assertEquals(line, JsonLine.safeText(line))
        assertEquals("link: arm=**:**:**:DD:EE:FF", JsonLine.safeText("link: arm=AA:BB:CC:DD:EE:FF"))
    }
}
