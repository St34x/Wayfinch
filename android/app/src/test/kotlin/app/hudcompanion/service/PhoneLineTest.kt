// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.PowerManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Spec B-25: one drop-log line per phone-state broadcast (screen, idle, power save, Bluetooth adapter). */
class PhoneLineTest {
    private val clock = PhoneClock(wallMs = 1_700_000_000_000, upMs = 42_000)
    private val phone =
        PhoneState(screenOn = false, idle = true, powerSave = null, serviceRunning = true, battery = 50)

    private fun line(
        action: String?,
        bt: Int = PhoneLine.NO_STATE,
    ) = PhoneLine.of(clock, action, bt, phone)

    @Test
    fun `screen, idle and power save give a phone_state line with the facts read at once`() {
        val facts = "screen=no idle=yes power_save=-"
        val head = "t=1700000000000 up=42000 ev=phone_state"
        assertEquals("$head cause=screen_on $facts", line(Intent.ACTION_SCREEN_ON))
        assertEquals("$head cause=screen_off $facts", line(Intent.ACTION_SCREEN_OFF))
        assertEquals("$head cause=idle $facts", line(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED))
        assertEquals("$head cause=power_save $facts", line(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
    }

    @Test
    fun `the adapter change gives a bt_state line with the broadcast's own state`() {
        val head = "t=1700000000000 up=42000 ev=bt_state"
        val action = BluetoothAdapter.ACTION_STATE_CHANGED
        assertEquals("$head bt=off", line(action, BluetoothAdapter.STATE_OFF))
        assertEquals("$head bt=turning_on", line(action, BluetoothAdapter.STATE_TURNING_ON))
        assertEquals("$head bt=on", line(action, BluetoothAdapter.STATE_ON))
        assertEquals("$head bt=turning_off", line(action, BluetoothAdapter.STATE_TURNING_OFF))
        assertEquals("$head bt=-", line(action), "no state extra")
    }

    @Test
    fun `the receiver listens to exactly the five broadcasts of the spec`() {
        val wanted =
            setOf(
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_SCREEN_OFF,
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED,
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED,
            )
        assertEquals(wanted, PhoneLine.CAUSES.keys)
    }

    @Test
    fun `the fgs_state line names the change and what the notification shows`() {
        assertEquals(
            "t=1700000000000 up=42000 ev=fgs_state fgs=on shows=link",
            PhoneLine.fgs(clock, FgsState.ON, waiting = false),
        )
        assertEquals(
            "t=1700000000000 up=42000 ev=fgs_state fgs=refused shows=waiting",
            PhoneLine.fgs(clock, FgsState.REFUSED, waiting = true),
        )
        assertEquals(
            "t=1700000000000 up=42000 ev=fgs_state fgs=off shows=link",
            PhoneLine.fgs(clock, FgsState.OFF, waiting = false),
        )
        assertEquals(FgsState.ON, FgsState.of(done = true))
        assertEquals(FgsState.REFUSED, FgsState.of(done = false))
    }

    @Test
    fun `planted negatives any other action or none writes nothing`() {
        assertNull(line(Intent.ACTION_BATTERY_CHANGED))
        assertNull(line("app.hudcompanion.service.LINK"))
        assertNull(line(null))
    }
}
