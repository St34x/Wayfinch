// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock

/**
 * Spec B-25 (F2 #11): the phone-state broadcasts while the link service runs: screen on / off, device idle mode, power
 * save mode and the Bluetooth adapter state. Registered at run time by [listen] (no manifest entry, not exported: the
 * system still delivers its own broadcasts to it), unregistered by what [listen] returns. Each broadcast becomes one
 * `phone_state` or `bt_state` line ([PhoneLine]) for [write], next to the drop records, so a drop can be read against
 * what the phone did before it. It starts nothing and changes no wish.
 */
internal class PhoneStateReceiver(
    private val facts: (Context) -> PhoneState,
    private val write: (String) -> Unit,
    private val bluetoothOn: () -> Unit = {},
) : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val bt = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, PhoneLine.NO_STATE)
        runCatching { PhoneLine.of(PhoneClock.now(), intent.action, bt, facts(context)) }.getOrNull()?.let(write)
        // spec B-32: a halt for Bluetooth off ends at STATE_ON with one attempt at once
        if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED && bt == BluetoothAdapter.STATE_ON) {
            runCatching { bluetoothOn() }
        }
    }

    /** Registers on [app] for the five broadcasts and returns the unregistering. */
    fun listen(app: Context): AutoCloseable {
        val filter = IntentFilter()
        PhoneLine.CAUSES.keys.forEach(filter::addAction)
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        app.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED)
        return AutoCloseable { app.unregisterReceiver(this) }
    }
}

/** The time of one line: wall ms and uptime ms (spec F9 `ts`, `up`). */
internal data class PhoneClock(
    val wallMs: Long,
    val upMs: Long,
) {
    companion object {
        fun now() = PhoneClock(System.currentTimeMillis(), SystemClock.elapsedRealtime())
    }
}

/** Spec B-22 `fgs_state`: the link service went foreground, was refused it, or left it. */
internal enum class FgsState {
    ON,
    REFUSED,
    OFF,
    ;

    companion object {
        /** The result of one `startForeground`: taken ([ON]) or refused. */
        fun of(done: Boolean): FgsState = if (done) ON else REFUSED
    }
}

/**
 * Spec B-25: the line of one phone-state broadcast. `bt_state` carries the adapter state of the broadcast itself
 * (`-` for a value it does not know); `phone_state` the cause and the screen, idle and power-save facts read at once.
 * Null for any other action. No address, name or text. Pure.
 */
internal object PhoneLine {
    /** The adapter broadcast had no state extra. */
    const val NO_STATE = -1

    /** The phone broadcasts of spec B-25, each with its `cause` word (the adapter's own: `bt_state`). */
    val CAUSES: Map<String, String> =
        mapOf(
            Intent.ACTION_SCREEN_ON to "screen_on",
            Intent.ACTION_SCREEN_OFF to "screen_off",
            PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED to "idle",
            PowerManager.ACTION_POWER_SAVE_MODE_CHANGED to "power_save",
        )

    fun of(
        clock: PhoneClock,
        action: String?,
        btState: Int,
        phone: PhoneState,
    ): String? {
        val head = "t=${clock.wallMs} up=${clock.upMs}"
        val cause = CAUSES[action]
        return when {
            action == BluetoothAdapter.ACTION_STATE_CHANGED -> "$head ev=bt_state bt=${btWord(btState) ?: "-"}"
            cause == null -> null
            else -> phoneState(head, cause, phone)
        }
    }

    private fun phoneState(
        head: String,
        cause: String,
        phone: PhoneState,
    ): String {
        val facts = "screen=${yesNo(phone.screenOn)} idle=${yesNo(phone.idle)} power_save=${yesNo(phone.powerSave)}"
        return "$head ev=phone_state cause=$cause $facts"
    }

    /** Spec B-22: the `fgs_state` line of one foreground change of the link service and what it shows. */
    fun fgs(
        clock: PhoneClock,
        state: FgsState,
        waiting: Boolean,
    ): String {
        val shows = if (waiting) "waiting" else "link"
        return "t=${clock.wallMs} up=${clock.upMs} ev=fgs_state fgs=${state.name.lowercase()} shows=$shows"
    }
}
