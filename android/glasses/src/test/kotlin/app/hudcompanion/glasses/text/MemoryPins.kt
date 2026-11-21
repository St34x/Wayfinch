// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.text.pin.ArmPair
import app.hudcompanion.glasses.text.pin.PinRead
import app.hudcompanion.glasses.text.pin.PinStore

/**
 * A pin store in memory; [broken] makes every read [PinRead.Unreadable], [refuses] makes every write and clear a
 * no-op that returns false (a commit that failed). Counts writes.
 */
internal class MemoryPins(
    private var pair: ArmPair? = null,
) : PinStore {
    var broken = false
    var refuses = false
    var writes = 0

    override fun read(): PinRead =
        when {
            broken -> PinRead.Unreadable
            pair == null -> PinRead.None
            else -> PinRead.Pinned(checkNotNull(pair))
        }

    override fun write(pair: ArmPair): Boolean {
        writes++
        if (!refuses) this.pair = pair
        return !refuses
    }

    override fun clear(): Boolean {
        if (!refuses) pair = null
        return !refuses
    }
}
