// SPDX-License-Identifier: Apache-2.0 AND MIT
// The model call is ported from Silero VAD's official Java example `SlieroVadOnnxModel.java` (MIT, Copyright (c)
// 2020-present Silero Team), examples/java-example; see THIRD_PARTY_NOTICES.md. Changes: 16 kHz and batch 1 only
// (our one stream), the model is opened from bytes after a sha256 check, one recurrent state per [model].
package app.hudcompanion.audio.vad

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.security.MessageDigest

/**
 * The Silero VAD model (`silero_vad.onnx`, MIT) in ONNX Runtime: one session for the process ([open], checked by
 * [MODEL_SHA256] first, so a changed asset never runs), and one [VadModel] with its own state per speech window
 * ([model]). The session runs on one intra-op and one inter-op thread, as in the Java example. No network: the model
 * comes from the APK's assets.
 */
public class SileroOnnx private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
) : AutoCloseable {
    /** A fresh model state (recurrent state and the 64-sample context) over the shared session. */
    public fun model(): VadModel = State()

    override fun close() {
        session.close()
    }

    /** Silero's per-stream state: `state [2, 1, 128]` and the last [CONTEXT] samples of the previous window. */
    private inner class State : VadModel {
        private var recurrent = Array(2) { Array(1) { FloatArray(STATE_SIZE) } }
        private val context = FloatArray(CONTEXT)

        override fun probability(window: FloatArray): Float {
            require(window.size == VadDetector.WINDOW_SAMPLES) { "window of ${window.size} samples" }
            val input = FloatArray(CONTEXT + window.size)
            context.copyInto(input)
            window.copyInto(input, CONTEXT)
            val x = OnnxTensor.createTensor(env, arrayOf(input))
            val s = OnnxTensor.createTensor(env, recurrent)
            val sr = OnnxTensor.createTensor(env, longArrayOf(SAMPLE_RATE))
            return try {
                session.run(mapOf("input" to x, "state" to s, "sr" to sr)).use { out -> read(out, input) }
            } finally {
                x.close()
                s.close()
                sr.close()
            }
        }

        /** Silero's outputs: the probability `[1, 1]` and the next state `[2, 1, 128]`; keeps the input's tail. */
        @Suppress("UNCHECKED_CAST") // reason: the shapes and types are Silero's documented model outputs
        private fun read(
            out: OrtSession.Result,
            input: FloatArray,
        ): Float {
            val p = (out[0].value as Array<FloatArray>)[0][0]
            recurrent = out[1].value as Array<Array<FloatArray>>
            input.copyInto(context, 0, input.size - CONTEXT)
            return p
        }

        override fun reset() {
            recurrent = Array(2) { Array(1) { FloatArray(STATE_SIZE) } }
            context.fill(0f)
        }
    }

    public companion object {
        /** The model's asset name in `:audio` (`src/main/assets`), copied from the Silero repository (MIT). */
        public const val MODEL_ASSET: String = "silero_vad.onnx"

        /** SHA-256 of the shipped model (Silero `src/silero_vad/data/silero_vad.onnx`, 2,327,524 B). */
        public const val MODEL_SHA256: String = "1a153a22f4509e292a94e67d6f9b85e8deb25b4988682b7e174c65279d8788e3"

        private const val CONTEXT = 64
        private const val STATE_SIZE = 128
        private const val SAMPLE_RATE = 16_000L

        /**
         * Opens the session from the model's bytes. [IllegalStateException] when the bytes are not the shipped model
         * (checked before ONNX Runtime is touched); an ONNX Runtime error or a missing native library passes through.
         */
        public fun open(model: ByteArray): SileroOnnx {
            val digest = MessageDigest.getInstance("SHA-256").digest(model).joinToString("") { "%02x".format(it) }
            check(digest == MODEL_SHA256) { "model sha256 mismatch" }
            val env = OrtEnvironment.getEnvironment()
            return OrtSession.SessionOptions().use { options ->
                options.setInterOpNumThreads(1)
                options.setIntraOpNumThreads(1)
                SileroOnnx(env, env.createSession(model, options))
            }
        }
    }
}
