// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val AUDIO_MS = "\"audioMs\": 4200"
private const val TEXT_LINE = "\"text\": \"what is on my calendar today\","
private const val STT_START = "\"stt\": "

private val streamed = fixtureText("valid", "msg.in-stt.json")

private fun edited(
    find: String,
    replace: String,
): String {
    check(streamed.split(find).size == 2) { "$find must occur once in the fixture" }
    return streamed.replace(find, replace)
}

/** The fixture with its whole `stt` value replaced by [block] (the block is the last member of the body). */
private fun withStt(block: String): String =
    streamed.substring(0, streamed.indexOf(STT_START)) + STT_START + block + "\n  }\n}\n"

private fun fromDevice(text: String): CodecResult<*> = inspect(text, Direction.D2S)

/** The `stt` block of `msg.in` (T1.164) with hostile values, through the phone's codec in the direction it sends. */
class CodecSttHostileTest {
    @Test
    fun `audioMs is accepted from 0 to 60000 and refused outside or when it is not an integer`() {
        for (good in listOf("0", "1", "60000")) {
            assertTrue(fromDevice(edited(AUDIO_MS, "\"audioMs\": $good")) is CodecResult.Ok, good)
        }
        val outside = listOf("-1", "60001", "9223372036854775807", "9223372036854775808", "-0.5")
        val floats = listOf("1e3", "4200.0", "4.2e3", "1e999", "NaN")
        val kinds = listOf("\"4200\"", "null", "true", "[4200]", "{}")
        for (bad in outside + floats + kinds) {
            assertTrue(fromDevice(edited(AUDIO_MS, "\"audioMs\": $bad")) is CodecResult.Refused, bad)
        }
    }

    @Test
    fun `an stt block that is not the closed object is refused`() {
        for (block in listOf("null", "[]", "\"soniox\"", "0", "true", "{}")) {
            assertTrue(fromDevice(withStt(block)) is CodecResult.Refused, block)
        }
        assertTrue(fromDevice(withStt(streamed.substringAfter(STT_START).substringBefore("\n  }"))) is CodecResult.Ok)
        val extras = listOf("\"partials\": [\"hi\"]", "\"audio\": \"AAAA\"", "\"transcript\": \"hi\"", "\"stt\": {}")
        for (extra in extras) {
            assertTrue(fromDevice(edited(AUDIO_MS, "$AUDIO_MS, $extra")) is CodecResult.Refused, extra)
        }
        assertTrue(fromDevice(edited(AUDIO_MS, "\"audioMS\": 4200")) is CodecResult.Refused)
        assertTrue(fromDevice(edited("\"provider\": \"soniox\",", "")) is CodecResult.Refused)
    }

    @Test
    fun `an stt block without text or sent the wrong way is refused`() {
        assertTrue(fromDevice(edited(TEXT_LINE, "")) is CodecResult.Refused)
        assertTrue(inspect(streamed, Direction.S2D) is CodecResult.Refused)
    }
}
