// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio

/**
 * The three calls [Lc3LibDecoder] makes into the native LC3 library (T1.453), so the wrapper's rules (frame size,
 * use after close, one free) are testable on the JVM with a fake. The real one is [MentraLc3Native].
 */
public interface Lc3Native {
    /** A decoder handle for 16 kHz, 10 ms frames; 0 = failed. */
    public fun open(): Long

    /** Decodes [frame] into PCM bytes (little-endian s16); null or a wrong size = the frame did not decode. */
    public fun decode(
        handle: Long,
        frame: ByteArray,
    ): ByteArray?

    public fun free(handle: Long)
}

/**
 * [Lc3Decoder] over [Lc3Native] (T1.453; the wrapper of spike S42, whose decode the operator heard as layout V1 on
 * 2026-11-02): opens at construction, frees once on [close]. A frame of another size is a caller bug
 * ([IllegalArgumentException]); a frame after [close] is [IllegalStateException]; a native error or a PCM answer of
 * the wrong size is null (the caller skips the frame).
 */
public class Lc3LibDecoder(
    private val native: Lc3Native,
) : Lc3Decoder {
    private var handle: Long = native.open()

    init {
        check(handle != 0L) { "LC3 decoder did not open" }
    }

    override fun decode(frame: ByteArray): ByteArray? {
        require(frame.size == Lc3Packets.FRAME_BYTES) { "frame of ${frame.size} B, want ${Lc3Packets.FRAME_BYTES}" }
        check(handle != 0L) { "decoder closed" }
        val pcm = native.decode(handle, frame) ?: return null
        return pcm.takeIf { it.size == Lc3Decoder.PCM_BYTES_PER_FRAME }
    }

    override fun close() {
        val open = handle
        handle = 0L
        if (open != 0L) native.free(open)
    }

    public companion object {
        /**
         * A decoder over [native], or null when the library cannot load or open (no native library for this ABI,
         * a JVM test without Android): the speech port then fails the turn as "no lc3 decoder" instead of crashing.
         */
        public fun openOrNull(native: () -> Lc3Native = { MentraLc3Native() }): Lc3Decoder? =
            runCatching { Lc3LibDecoder(native()) }
                .onFailure { if (it !is LinkageError && it !is IllegalStateException) throw it }
                .getOrNull()
    }
}
