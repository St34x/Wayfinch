// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.vad

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.security.MessageDigest

/**
 * The model's integrity on the JVM (ONNX Runtime itself needs the device: the instrumented test runs the real model).
 * The shipped asset is Silero's `silero_vad.onnx` (2,327,524 B) with the pinned sha256, and any other bytes are refused
 * before ONNX Runtime is touched, so the window falls back to the pass-through gate.
 */
class SileroOnnxTest {
    @Test
    fun `the shipped model asset has the pinned size and sha256`() {
        val bytes = File("src/main/assets/${SileroOnnx.MODEL_ASSET}").readBytes()
        assertEquals(2_327_524, bytes.size)
        val hex = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(SileroOnnx.MODEL_SHA256, hex)
    }

    @Test
    fun `bytes that are not the shipped model are refused before the runtime opens them`() {
        val error = assertThrows<IllegalStateException> { SileroOnnx.open(ByteArray(16)) }
        assertEquals("model sha256 mismatch", error.message)
    }
}
