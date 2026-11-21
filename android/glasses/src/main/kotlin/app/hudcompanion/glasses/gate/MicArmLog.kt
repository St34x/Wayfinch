// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/** Why the mic tap refused a packet (T1.458; the counter line names each). */
internal enum class MicDrop(
    val key: String,
) {
    NO_COLLECTOR("no_collector"),
    SIZE("size"),
    NOT_OWNER("not_owner"),
    CLOSED("closed"),
    OTHER_ARM("other_arm"),
}

/**
 * The per-arm counters of the mic (T1.458, T1.461): every packet the driver read from an arm is counted once: as
 * accepted or dropped at the tap with its [MicDrop] reason, or as the driver's duplicate (the same counter as that
 * arm's packet before). The raw trailer counter of every packet is read before the duplicate check: the line shows the
 * arm's last counter and how many counters it skipped (a gap of 2..127; a larger one is a late copy, Faceclaw's rule).
 * The arm's first packet and every [EVERY]th give one line `audio: arm=<L|R|?> packets=N accepted=N dropped=N
 * no_collector=N size=N not_owner=N closed=N other_arm=N dup=N counter=N missed=N`, duplicates included. Counts only,
 * never a byte of audio. Thread-safe: each arm's packets may come on their own Bluetooth thread; the line is written
 * outside the lock.
 */
internal class MicArmLog(
    private val log: (String) -> Unit,
) {
    private class Arm {
        var packets = 0L
        var accepted = 0L
        val drops = LongArray(MicDrop.entries.size)
        var duplicates = 0L
        var counter = NO_COUNTER
        var missed = 0L
    }

    private val arms = HashMap<String, Arm>()

    fun accepted(arm: String) = count(arm) { it.accepted++ }

    fun dropped(
        arm: String,
        why: MicDrop,
    ) = count(arm) { it.drops[why.ordinal]++ }

    fun duplicate(arm: String) = count(arm) { it.duplicates++ }

    /** The trailer counter of one packet of [name] before the duplicate check (-1: the packet has none). */
    fun raw(
        name: String,
        counter: Int,
    ) {
        if (counter < 0) return
        synchronized(arms) {
            val arm = arms.getOrPut(name, ::Arm)
            val gap = (counter - arm.counter) and COUNTER_MASK
            if (arm.counter != NO_COUNTER && gap in 2 until LATE_GAP) arm.missed += gap - 1
            arm.counter = counter
        }
    }

    private fun count(
        name: String,
        outcome: (Arm) -> Unit,
    ) {
        val line =
            synchronized(arms) {
                val arm = arms.getOrPut(name, ::Arm)
                arm.packets++
                outcome(arm)
                if (arm.packets == 1L || arm.packets % EVERY == 0L) line(name, arm) else null
            }
        line?.let(log)
    }

    private fun line(
        name: String,
        arm: Arm,
    ): String {
        val reasons = MicDrop.entries.joinToString(" ") { "${it.key}=${arm.drops[it.ordinal]}" }
        val dropped = arm.drops.sum()
        return "audio: arm=$name packets=${arm.packets} accepted=${arm.accepted} dropped=$dropped $reasons " +
            "dup=${arm.duplicates} counter=${arm.counter} missed=${arm.missed}"
    }

    companion object {
        /** One counter line per this many packets of an arm (a packet holds 5 LC3 frames of 10 ms: 50 = 2.5 s). */
        const val EVERY = 50L
        private const val NO_COUNTER = -1
        private const val COUNTER_MASK = 0xFF
        private const val LATE_GAP = 128
    }
}
