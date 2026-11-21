// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCallback
import android.content.Context
import android.content.ContextWrapper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** What [GattConnect.connect] does with an error raised inside it: a VM error goes on, anything else is a stop. */
class GattConnectErrorsTest {
    private val lines = mutableListOf<String>()
    private var failures = 0
    private var failure: () -> Throwable = { OutOfMemoryError() }
    private val addressRead = GattConnect.addressOf
    private val device =
        BluetoothDevice::class.java
            .getDeclaredConstructor()
            .apply { isAccessible = true }
            .newInstance()

    @BeforeEach
    fun install() {
        DriverHooks.linkClosed = false
        GattConnect.addressOf = { null } // this module's android.jar throws from getAddress
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = ContextWrapper(null)

                override fun owns(callback: BluetoothGattCallback): Boolean = true

                override fun admits(address: String?): Boolean = true

                /** The first log line of a connect raises [failure] (the log runs inside the guarded block). */
                override fun log(message: String) {
                    lines += message
                    if (failures++ == 0) throw failure()
                }
            }
    }

    @AfterEach
    fun reset() {
        GattConnect.addressOf = addressRead
        DriverHooks.listener = null
        DriverHooks.connectMode = ConnectMode.AUTO
        DriverHooks.connectApiUsed = null
        DriverHooks.linkClosed = false
    }

    private fun connect() = GattConnect.connect(device, ContextWrapper(null), object : BluetoothGattCallback() {})

    @Test
    fun `a VM error raised while a connect is opened goes on in every mode`() {
        for (mode in ConnectMode.entries) {
            failures = 0
            DriverHooks.connectMode = mode
            assertThrows(OutOfMemoryError::class.java, { connect() }, "mode $mode")
        }
    }

    @Test
    fun `a VM error raised while a connect is vetoed goes on and no overload is tried`() {
        DriverHooks.linkClosed = true
        assertThrows(OutOfMemoryError::class.java) { connect() }
        assertNull(DriverHooks.connectApiUsed)
    }

    @Test
    fun `a listener whose log throws anything but a VM error loses that line, the connect goes on to a stop`() {
        for (other in listOf<() -> Throwable>({ AssertionError("x") }, { IllegalStateException("x") })) {
            failures = 0
            lines.clear()
            failure = other
            DriverHooks.connectMode = ConnectMode.LEGACY
            assertNull(connect())
            assertEquals("G2: connect-api=LEGACY", lines.first(), "the thrown line was the first")
            assertTrue(lines.last().startsWith("G2: connect stop mode=LEGACY "), lines.toString())
        }
    }
}
