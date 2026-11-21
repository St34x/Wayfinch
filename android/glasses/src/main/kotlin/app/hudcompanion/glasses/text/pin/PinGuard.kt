// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.pin

/**
 * The pin rules. With a pin only its two addresses connect; before a pin only the pair of the current attempt (the
 * bonded G2 arms); an unreadable store connects nothing. The first connect that completes auth pins its pair, and a
 * stored pin changes only by [forget].
 */
internal class PinGuard(
    private val store: PinStore,
) {
    @Volatile private var attempt: ArmPair? = null

    /**
     * True after a pin write the store did not take (or threw); cleared by a pin that is in place. While set, nothing
     * is admitted and the adapter's gate passes no frame. Cleared in practice only by a new adapter (a new guard).
     */
    @Volatile var writeFailed: Boolean = false
        private set

    /** The pair to connect to: the pin, else [bonded]; null = no connect (unreadable store or no bonded pair). */
    fun target(bonded: () -> ArmPair?): ArmPair? {
        val target =
            when (val read = store.read()) {
                is PinRead.Pinned -> read.pair
                PinRead.None -> bonded()
                PinRead.Unreadable -> null
            }
        attempt = target
        return target
    }

    /** False for every address while [writeFailed] is set (d8: no further connect after a failed pin write). */
    fun admits(address: String?): Boolean =
        !writeFailed &&
            when (val read = store.read()) {
                is PinRead.Pinned -> read.pair.has(address)
                PinRead.None -> attempt?.has(address) == true
                PinRead.Unreadable -> false
            }

    /**
     * Auth completed on the attempt's pair: pins it when no pin exists yet; an existing pin is never replaced. False
     * only when a pin was due and the store did not take it or threw; that sets [writeFailed] (the adapter then
     * stays in ERROR). Synchronised with [forget], so a forget during auth runs after the pin write and drops it.
     */
    @Synchronized
    fun authCompleted(): Boolean {
        val pair = attempt
        val stored = pair == null || store.read() != PinRead.None || tryWrite(pair)
        writeFailed = !stored
        return stored
    }

    @Suppress("TooGenericExceptionCaught") // any store failure is a pin that was not taken; errors go on
    private fun tryWrite(pair: ArmPair): Boolean =
        try {
            store.write(pair)
        } catch (_: Exception) {
            false
        }

    /** False when the store did not drop the pin (it may still be in place). Never runs inside [authCompleted]. */
    @Synchronized
    fun forget(): Boolean {
        attempt = null
        return store.clear()
    }
}
