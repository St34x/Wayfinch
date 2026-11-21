// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.link

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** One moment as the drop record writes it (spec B-18): wall-clock ms and the link clock's ms since boot. */
public data class Stamp(
    val wallMs: Long,
    val uptimeMs: Long,
) {
    override fun toString(): String = "$wallMs/$uptimeMs"
}

/** What the drop record carries of both arms at the end of a link (spec B-18, B-15, B-11, 0.1 `write_fail`). */
public data class ArmFacts(
    val lastTxLeft: Stamp? = null,
    val lastRxLeft: Stamp? = null,
    val lastTxRight: Stamp? = null,
    val lastRxRight: Stamp? = null,
    val writeFail: Int? = null,
    val rssiLeft: Int? = null,
    val rssiRight: Int? = null,
    val firmware: String? = null,
)

/**
 * The per-arm liveness facts of one link for the drop record (T1.450): spec B-18 `last_tx` (a write the arm's client
 * reported done) and `last_rx` (any notification, keep-alive echoes included), B-15 the RSSI read with each keep-alive,
 * B-11 the firmware versions, and the count of writes the stack reported failed (`write_fail`). Arms are "LEFT" and
 * "RIGHT". Thread-safe: frames come from the Bluetooth threads, the record is read under the supervisor's lock.
 */
public class ArmStamps(
    private val uptime: () -> Long,
    private val wall: () -> Long = System::currentTimeMillis,
) {
    private val tx = ConcurrentHashMap<String, Stamp>()
    private val rx = ConcurrentHashMap<String, Stamp>()
    private val rssi = ConcurrentHashMap<String, Int>()
    private val fw = ConcurrentHashMap<String, String>()
    private val failed = AtomicInteger()

    private fun now() = Stamp(wall(), uptime())

    /** A write to [arm] completed; a [status] other than 0 also counts one failed write. */
    public fun sent(
        arm: String,
        status: Int,
    ) {
        tx[arm] = now()
        if (status != 0) failed.incrementAndGet()
    }

    public fun heard(arm: String) {
        rx[arm] = now()
    }

    public fun rssi(
        arm: String,
        value: Int,
    ) {
        rssi[arm] = value
    }

    /** Reads a firmware version line of the driver (`G2: Left firmware: x`); false when [line] is none. */
    public fun firmwareLine(line: String): Boolean {
        val arm =
            when {
                line.startsWith(LEFT_FW) -> "L"
                line.startsWith(RIGHT_FW) -> "R"
                else -> null
            }
        if (arm != null) fw[arm] = line.substringAfter(FW_MARK).filter { it.isLetterOrDigit() || it in VERSION_MARKS }
        return arm != null
    }

    /** The facts now, for one drop record. */
    public fun facts(): ArmFacts =
        ArmFacts(
            lastTxLeft = tx[LEFT],
            lastRxLeft = rx[LEFT],
            lastTxRight = tx[RIGHT],
            lastRxRight = rx[RIGHT],
            writeFail = failed.get(),
            rssiLeft = rssi[LEFT],
            rssiRight = rssi[RIGHT],
            firmware = firmware(),
        )

    private fun firmware(): String? =
        fw.entries
            .sortedBy { it.key }
            .joinToString(",") { it.key + it.value }
            .ifEmpty { null }

    private companion object {
        const val LEFT = "LEFT"
        const val RIGHT = "RIGHT"
        const val FW_MARK = "firmware: "
        const val LEFT_FW = "G2: Left firmware: "
        const val RIGHT_FW = "G2: Right firmware: "
        const val VERSION_MARKS = ".-_"
    }
}
