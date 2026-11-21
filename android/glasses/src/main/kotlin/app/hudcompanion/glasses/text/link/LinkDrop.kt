// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.link

/**
 * One record of the drop log (T1.450): what the glasses side knows of a link that ended. No address, no name, no
 * payload: arm, GATT status, who closed it, why, how long it lived, and the keep-alive stamps; spec B-74 adds the
 * link state before the end, the `ended_by` cause, the negotiated MTU per arm and the connection priority last asked
 * for (null = not known). The app adds the phone state, the ladder and the app version ([LinkDropSink]).
 */
public data class LinkDrop(
    val arm: String,
    val gattStatus: Int?,
    val closedBy: String,
    val reason: String,
    val livedMs: Long?,
    val lastSentAgoMs: Long?,
    val lastEchoAgoMs: Long?,
    val glassesBattery: Int?,
    val stateBefore: String? = null,
    val endedBy: String? = null,
    val mtuLeft: Int? = null,
    val mtuRight: Int? = null,
    val priority: String? = null,
    val arms: ArmFacts? = null,
) {
    public companion object {
        public const val US: String = "us"
        public const val REMOTE: String = "remote"
        public const val OS: String = "os"

        /** GATT_CONN_TERMINATE_PEER_USER: the glasses ended the link. */
        private const val PEER_TERMINATED = 19

        /** Who closed a link the radio reported down with [status]: 19 = the glasses, anything else = the phone OS. */
        public fun closedByOf(status: Int): String = if (status == PEER_TERMINATED) REMOTE else OS
    }
}

/** Where the adapter sends each [LinkDrop]; the app writes it to the drop log file. */
public fun interface LinkDropSink {
    public fun drop(record: LinkDrop)
}

/**
 * What the link asks of the driver on its own timer (T1.450): spec B-20 the hourly time sync of both arms, B-15 the
 * RSSI read of an arm with its keep-alive, one log line (B-11: an unanswered device-info request). No-ops by default.
 */
public interface LinkActions {
    public fun syncTime() {}

    public fun readRssi(left: Boolean) {}

    public fun note(line: String) {}
}

/** One plain hint the app shows under the glasses state (a string resource there). */
public enum class LinkHint {
    /** Auth was refused or never answered: the Even app probably still holds the glasses. */
    CLOSE_VENDOR_APP,

    /** Spec B-03: no pin and no bonded G2 pair: pair the glasses in Android settings first. */
    PAIR_FIRST,
}

/** Runs [run] once after [delayMs] on the link timer thread; the result cancels it. */
public fun interface LinkTimer {
    public fun after(
        delayMs: Long,
        run: () -> Unit,
    ): () -> Unit
}
