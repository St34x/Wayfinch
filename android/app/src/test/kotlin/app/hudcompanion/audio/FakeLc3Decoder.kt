// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio

/**
 * A test double of [Lc3Decoder] (T1.444); it lives in the app's unit-test sources, the only place that uses it, so no
 * APK carries it (the real one is Lc3LibDecoder, T1.453). It
 * decodes nothing: the PCM of a frame is [Lc3Decoder.PCM_BYTES_PER_FRAME] bytes in which every 16-bit sample equals
 * the frame's first byte (0 to 255), so a test sees which frame became which PCM. The call numbers (0-based) in
 * [failAt] return null. [decoded] keeps copies of the frames in call order. Not thread-safe.
 */
public class FakeLc3Decoder(
    private val failAt: Set<Int> = emptySet(),
) : Lc3Decoder {
    private val seen = mutableListOf<ByteArray>()

    /** Frames passed to [decode], in order, failed calls included. */
    public val decoded: List<ByteArray> get() = seen.toList()

    /** True after [close]. */
    public var closed: Boolean = false
        private set

    override fun decode(frame: ByteArray): ByteArray? {
        check(!closed) { "decoder closed" }
        require(frame.size == Lc3Packets.FRAME_BYTES) { "frame of ${frame.size} B, want ${Lc3Packets.FRAME_BYTES}" }
        val call = seen.size
        seen += frame.copyOf()
        if (call in failAt) return null
        val sample = frame[0].toInt() and BYTE_MASK
        return ByteArray(Lc3Decoder.PCM_BYTES_PER_FRAME) { i -> if (i % 2 == 0) sample.toByte() else 0 }
    }

    override fun close() {
        closed = true
    }

    private companion object {
        const val BYTE_MASK = 0xFF
    }
}
