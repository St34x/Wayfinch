// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SonioxProtocolTest {
    private fun start(params: SonioxStreamParams): Map<*, *> =
        StrictJson.parse(SonioxProtocol.startMessage(params)) as Map<*, *>

    @Test
    fun `a grant gives the model, PCM s16le 16000 Hz 1 channel and endpoint detection on`() {
        val message = start(SonioxStreamParams(model = "stt-rt-v6"))
        assertEquals("stt-rt-v6", message[SonioxFields.MODEL])
        assertEquals("pcm_s16le", message[SonioxFields.AUDIO_FORMAT])
        assertEquals(16000.0, message[SonioxFields.SAMPLE_RATE])
        assertEquals(1.0, message[SonioxFields.NUM_CHANNELS])
        assertEquals(true, message[SonioxFields.ENABLE_ENDPOINT_DETECTION])
    }

    @Test
    fun `the start message wire text is pinned`() {
        val text = SonioxProtocol.startMessage(SonioxStreamParams(model = "stt-rt-v6", maxEndpointDelayMs = 1500))
        assertEquals(
            """{"audio_format":"pcm_s16le","sample_rate":16000,"num_channels":1,"model":"stt-rt-v6",""" +
                """"language_hints":["ru","uk","en","fr"],"enable_language_identification":true,""" +
                """"enable_endpoint_detection":true,"max_endpoint_delay_ms":1500}""",
            text,
        )
    }

    @Test
    fun `the start message holds no key, token, context or device field`() {
        val keys = start(SonioxStreamParams(model = "stt-rt-v6", maxEndpointDelayMs = 1500)).keys
        assertEquals(
            setOf(
                "audio_format",
                "sample_rate",
                "num_channels",
                "model",
                "language_hints",
                "enable_language_identification",
                "enable_endpoint_detection",
                "max_endpoint_delay_ms",
            ),
            keys,
        )
        assertFalse(SonioxProtocol.startMessage(SonioxStreamParams(model = "m")).contains("api_key"))
    }

    @Test
    fun `hints of the grant are used, and ru uk en fr only when it carries none`() {
        val own = start(SonioxStreamParams(model = "m", languageHints = listOf("de")))
        assertEquals(listOf("de"), own[SonioxFields.LANGUAGE_HINTS])
        val none = start(SonioxStreamParams(model = "m"))
        assertEquals(listOf("ru", "uk", "en", "fr"), none[SonioxFields.LANGUAGE_HINTS])
    }

    @Test
    fun `the delay field is left out when the grant has no value`() {
        assertFalse(start(SonioxStreamParams(model = "m")).containsKey(SonioxFields.MAX_ENDPOINT_DELAY_MS))
    }

    @Test
    fun `quotes, backslashes and control characters in a value stay valid JSON`() {
        val model = "a\"b\\c\n\u0001"
        assertEquals(model, start(SonioxStreamParams(model = model))[SonioxFields.MODEL])
    }

    @Test
    fun `the finalize message is the finalize type object`() {
        assertEquals("""{"type":"finalize"}""", SonioxProtocol.finalizeMessage())
    }

    @Test
    fun `the keepalive message is the keepalive type object`() {
        assertEquals("""{"type":"keepalive"}""", SonioxProtocol.keepaliveMessage())
    }

    @Test
    fun `the ping message is the ping type object with the id`() {
        assertEquals("""{"type":"ping","id":1}""", SonioxProtocol.pingMessage(1))
        assertEquals("""{"type":"ping","id":42}""", SonioxProtocol.pingMessage(42))
    }

    @Test
    fun `a stream builds its start message once`() {
        val stream = SttAssembly(SonioxStreamParams(model = "m"))
        stream.start()
        assertThrows(IllegalStateException::class.java) { stream.start() }
    }
}
