// SPDX-License-Identifier: Apache-2.0
// Ported from MentraOS `PcmFrameAssembler` (Apache-2.0, Copyright 2026 Mentra Labs, Inc.),
// mobile/modules/bluetooth-sdk/android/src/main/java/com/mentra/bluetoothsdk/stt/SpeechActivityEngine.kt;
// see THIRD_PARTY_NOTICES.md. Changes: our package, explicit API, no silence feed (the gate gets every frame).
package app.hudcompanion.audio.vad

/**
 * Splits 16-bit little-endian mono PCM into fixed-size float frames of [frameSize] samples (Silero: 512 at 16 kHz).
 * Chunks of any length are accepted, odd byte counts included: leftover samples and a dangling byte carry over to the
 * next chunk, so no audio is skipped. Not thread-safe (one gate, one thread).
 */
public class PcmFrameAssembler(
    private val frameSize: Int = VadDetector.WINDOW_SAMPLES,
) {
    private val frame = FloatArray(frameSize)
    private var filled = 0
    private var pendingByte = -1

    /** Adds [bytes]; [onFrame] gets a fresh copy of each frame that became full, in order. */
    public fun push(
        bytes: ByteArray,
        onFrame: (FloatArray) -> Unit,
    ) {
        var i = 0
        if (pendingByte >= 0 && bytes.isNotEmpty()) {
            add(pendingByte or (bytes[0].toInt() shl BYTE_BITS), onFrame)
            pendingByte = -1
            i = 1
        }
        while (i + 1 < bytes.size) {
            add((bytes[i].toInt() and BYTE_MASK) or (bytes[i + 1].toInt() shl BYTE_BITS), onFrame)
            i += 2
        }
        if (i < bytes.size) pendingByte = bytes[i].toInt() and BYTE_MASK
    }

    /** Forgets the samples of a frame not yet full and a dangling byte. */
    public fun clear() {
        filled = 0
        pendingByte = -1
    }

    private fun add(
        sample16: Int,
        onFrame: (FloatArray) -> Unit,
    ) {
        frame[filled++] = sample16.toShort() / FULL_SCALE
        if (filled == frameSize) {
            filled = 0
            onFrame(frame.copyOf())
        }
    }

    private companion object {
        private const val BYTE_BITS = 8
        private const val BYTE_MASK = 0xff
        private const val FULL_SCALE = 32768f
    }
}
