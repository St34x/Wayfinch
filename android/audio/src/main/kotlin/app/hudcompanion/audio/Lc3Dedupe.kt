// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio

/**
 * Drops the second copy of a mic packet when both arms send the same audio (spec D-14, B-49; T1.453). The driver's
 * mic hook does not say which arm a packet came from and only drops a copy that follows its original directly, so
 * this compares the packet's frame bytes (the first [Lc3Packets.FRAMES_ONLY_BYTES]) with the last [window] packets
 * of the turn: an equal one is a duplicate. Distinct speech frames never repeat byte for byte in practice; a run of
 * equal silence frames loses at most the repeats inside the window. One instance per turn, one thread.
 */
public class Lc3Dedupe(
    private val window: Int = DEFAULT_WINDOW,
) {
    private val recent = ArrayDeque<String>()

    /** Packets dropped as duplicates since construction. */
    public var duplicates: Long = 0
        private set

    /** True for a packet not seen in the window (it is remembered); false for a duplicate (counted). */
    public fun fresh(packet: ByteArray): Boolean {
        val key = packet.copyOf(minOf(packet.size, Lc3Packets.FRAMES_ONLY_BYTES)).contentToString()
        if (key in recent) {
            duplicates++
            return false
        }
        recent.addLast(key)
        if (recent.size > window) recent.removeFirst()
        return true
    }

    public companion object {
        /** 8 packets = 400 ms: covers any skew between the two arms' notifications seen so far. */
        public const val DEFAULT_WINDOW: Int = 8
    }
}
