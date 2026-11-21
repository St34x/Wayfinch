// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCallback
import android.content.Context
import android.content.ContextWrapper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * [GattConnect]: mode selection, stops and the connect veto. The unit-test android.jar throws "not mocked" from every
 * connectGatt, so the log lines show which overload was reached and in which order.
 */
class GattConnectTest {
    private val lines = mutableListOf<String>()
    private var permissionMissing = 0
    private var stopped = 0
    private var stoppedHook: () -> Unit = {}
    private var permissionHook: () -> Unit = {}
    private val device =
        BluetoothDevice::class.java
            .getDeclaredConstructor()
            .apply { isAccessible = true }
            .newInstance()
    private val vetoLine = "G2: connect vetoed, the app is closing the link"
    private val pinLine = "G2: connect refused, the device is not the pinned pair"
    private var admitted: (String?) -> Boolean = { true }
    private var owned: (BluetoothGattCallback) -> Boolean = { true }
    private var asked = false
    private var askedAbout: String? = null
    private val addressRead = GattConnect.addressOf
    private val address = List(6) { "3C" }.joinToString(":") // built at run time: no literal address in the source

    private fun listener() =
        object : DriverHooks.Listener {
            override val context: Context get() = ContextWrapper(null)

            override fun owns(callback: BluetoothGattCallback): Boolean = owned(callback)

            override fun admits(address: String?): Boolean {
                asked = true
                askedAbout = address
                return admitted(address)
            }

            override fun log(message: String) {
                lines += message
            }

            override fun permissionMissing() {
                permissionMissing++
                permissionHook()
            }

            override fun connectStopped() {
                stopped++
                stoppedHook()
            }
        }

    init {
        DriverHooks.listener = listener()
        DriverHooks.linkClosed = false
        GattConnect.addressOf = { address } // this module's android.jar throws from getAddress
    }

    @AfterEach
    fun reset() {
        GattConnect.addressOf = addressRead
        DriverHooks.listener = null
        DriverHooks.connectMode = ConnectMode.AUTO
        DriverHooks.connectApiUsed = null
        DriverHooks.autoConnect = false
        DriverHooks.linkClosed = false
    }

    private fun connect() = GattConnect.connect(device, ContextWrapper(null), object : BluetoothGattCallback() {})

    @Test
    fun `LEGACY goes straight to the old overload, a failure is a logged stop and null`() {
        DriverHooks.connectMode = ConnectMode.LEGACY
        assertNull(connect())
        val stop = "G2: connect stop mode=LEGACY RuntimeException, no fallback"
        assertEquals(listOf("G2: connect-api=LEGACY", stop), lines)
        assertEquals(ConnectMode.LEGACY, DriverHooks.connectApiUsed)
        assertEquals(0, permissionMissing)
    }

    @Test
    fun `NEW does not fall back, and its failure is a logged stop and null`() {
        DriverHooks.connectMode = ConnectMode.NEW
        assertNull(connect())
        assertEquals(ConnectMode.NEW, DriverHooks.connectApiUsed)
        assertFalse(lines.any { it.contains("LEGACY") && !it.contains("mode=") })
        assertTrue(lines.last().startsWith("G2: connect stop mode=NEW "), lines.toString())
    }

    @Test
    fun `AUTO falls back to the old overload when NEW throws`() {
        assertNull(connect())
        assertTrue(lines.any { it.contains("connect-api=NEW failed") })
        assertEquals("G2: connect-api=LEGACY", lines[lines.size - 2])
        assertEquals(ConnectMode.LEGACY, DriverHooks.connectApiUsed)
    }

    @Test
    fun `a background connect is logged once before the overload, a direct connect logs no such line`() {
        DriverHooks.connectMode = ConnectMode.LEGACY
        assertNull(connect())
        assertFalse(lines.contains(GattConnect.AUTO_LINE), lines.toString())
        lines.clear()
        DriverHooks.autoConnect = true
        assertNull(connect())
        assertEquals(listOf(GattConnect.AUTO_LINE, "G2: connect-api=LEGACY"), lines.take(2))
    }

    @Test
    fun `both overloads pass the one autoConnect value and LE transport, never a fixed false`() {
        val source = File("src/main/kotlin/app/hudcompanion/g2driver/GattConnect.kt").readText()
        assertTrue(source.contains(".setAutoConnectEnabled(auto)"), "NEW overload")
        assertTrue(source.contains("connectGatt(context, auto, callback, BluetoothDevice.TRANSPORT_LE)"), "LEGACY")
        assertFalse(source.contains("setAutoConnectEnabled(false)"))
        assertFalse(source.contains("connectGatt(context, false"))
    }

    @Test
    fun `a SecurityException is a permission stop reported to the listener, a stop line names the type only`() {
        assertNull(GattConnect.stop(SecurityException("BLUETOOTH_CONNECT AA:BB:CC:DD:EE:FF")))
        val expected = "G2: connect stop mode=AUTO SecurityException, Nearby devices permission needed, no fallback"
        assertEquals(listOf(expected), lines)
        assertEquals(1, permissionMissing)
        assertNull(GattConnect.stop(IllegalStateException("device AA:BB:CC:DD:EE:FF serial ABCD1234")))
        assertEquals("G2: connect stop mode=AUTO IllegalStateException, no fallback", lines.last())
        assertEquals(1, permissionMissing)
    }

    @Test
    fun `every stop tells the listener once, after the log line, so the app can stop the scan`() {
        DriverHooks.connectMode = ConnectMode.LEGACY
        stoppedHook = { assertTrue(lines.last().startsWith("G2: connect stop "), lines.toString()) }
        assertNull(connect())
        assertEquals(1, stopped)
        assertNull(GattConnect.stop(SecurityException("x")))
        assertEquals(2, stopped)
    }

    @Test
    fun `a listener that throws in connectStopped is contained, a VM error goes on`() {
        stoppedHook = { throw LinkageError("AA:BB:CC:DD:EE:FF") }
        assertNull(GattConnect.stop(IllegalStateException("first")))
        assertEquals("G2: connect stop hook failed LinkageError", lines.last())
        assertFalse(lines.any { it.contains("AA:BB") })
        stoppedHook = { throw StackOverflowError() }
        assertThrows(StackOverflowError::class.java) { GattConnect.stop(IllegalStateException("second")) }
    }

    @Test
    fun `a listener that throws in permissionMissing is contained and connectStopped still runs`() {
        permissionHook = { throw IllegalStateException("AA:BB:CC:DD:EE:FF") }
        assertNull(GattConnect.stop(SecurityException("x")))
        assertEquals("G2: connect stop hook failed IllegalStateException", lines.last())
        assertEquals(1, stopped)
        assertFalse(lines.any { it.contains("AA:BB") })
        permissionHook = { throw StackOverflowError() }
        assertThrows(StackOverflowError::class.java) { GattConnect.stop(SecurityException("y")) }
    }

    @Test
    fun `a stop with no listener installed returns null and throws nothing`() {
        DriverHooks.listener = null
        assertNull(GattConnect.stop(IllegalStateException("x")))
        assertEquals(0, stopped)
    }

    @Test
    fun `with the link closed every connect is refused before it opens a client`() {
        DriverHooks.linkClosed = true
        repeat(5) { assertNull(connect()) }
        assertEquals(List(5) { vetoLine }, lines)
        assertNull(DriverHooks.connectApiUsed, "no overload was tried")
        assertEquals(0, stopped, "a veto is not a connect stop")
        assertEquals(0, permissionMissing)
    }

    @Test
    fun `the veto is process-wide, a new listener does not lift it, lowering the flag does`() {
        DriverHooks.linkClosed = true
        DriverHooks.listener = listener()
        assertNull(connect())
        assertNull(DriverHooks.connectApiUsed)
        DriverHooks.linkClosed = false
        DriverHooks.connectMode = ConnectMode.LEGACY
        assertNull(connect())
        assertTrue(lines.contains("G2: connect-api=LEGACY"), lines.toString())
    }

    @Test
    fun `with no listener installed the connect is refused`() {
        DriverHooks.listener = null
        assertNull(connect())
        assertNull(DriverHooks.connectApiUsed)
    }

    @Test
    fun `a device the listener does not admit is refused before any overload, a throwing check admits nothing`() {
        for (check in listOf<(String?) -> Boolean>({ false }, { error("store gone") })) {
            lines.clear()
            admitted = check
            DriverHooks.connectMode = ConnectMode.LEGACY
            assertNull(connect())
            assertEquals(listOf(pinLine), lines)
            assertNull(DriverHooks.connectApiUsed, "no overload was tried")
            assertEquals(0, stopped, "a refusal is not a connect stop")
        }
        assertTrue(asked && askedAbout == address, "the check is asked with the device's address")
    }

    @Test
    fun `the check gets what the address read returns, a read that throws admits nothing`() {
        DriverHooks.connectMode = ConnectMode.LEGACY
        admitted = { it == address }
        connect()
        assertEquals(ConnectMode.LEGACY, DriverHooks.connectApiUsed, "control: the admitted address reached the open")
        DriverHooks.connectApiUsed = null
        lines.clear()
        GattConnect.addressOf = { error("not mocked") }
        assertNull(connect())
        assertEquals(listOf(pinLine), lines)
        assertNull(DriverHooks.connectApiUsed, "no overload was tried")
    }

    @Test
    fun `the address seam keeps its one read, nothing in the module's main code assigns it`() {
        val main =
            generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
                .first { File(it, "UPSTREAM.md").isFile }
                .resolve("src/main/kotlin")
        val assigned = Regex("""\baddressOf\s*=(?!=)""")
        val offenders = main.walk().filter { it.isFile && assigned.containsMatchIn(it.readText()) }.toList()
        assertEquals(emptyList<File>(), offenders)
        val shim = File(main, "app/hudcompanion/g2driver/GattConnect.kt").readText()
        assertTrue("var addressOf: (BluetoothDevice) -> String? = { it.address }" in shim)
    }

    @Test
    fun `the default listener owns no callback and admits no device`() {
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = ContextWrapper(null)

                override fun admits(address: String?): Boolean = true

                override fun log(message: String) {
                    lines += message
                }
            }
        assertNull(connect())
        assertNull(DriverHooks.connectApiUsed, "the default owner check let a callback through")
        assertEquals(listOf(vetoLine), lines)
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = ContextWrapper(null)

                override fun owns(callback: BluetoothGattCallback): Boolean = true

                override fun log(message: String) {
                    lines += message
                }
            }
        assertNull(connect())
        assertNull(DriverHooks.connectApiUsed)
        assertEquals(listOf(vetoLine, pinLine), lines)
    }

    @Test
    fun `a callback the listener does not own is refused before any overload, a throwing check owns nothing`() {
        val checks = listOf<(BluetoothGattCallback) -> Boolean>({ false }, { error("driver gone") })
        for (check in checks) {
            lines.clear()
            owned = check
            DriverHooks.connectMode = ConnectMode.LEGACY
            assertNull(connect())
            assertEquals(listOf(vetoLine), lines)
            assertNull(DriverHooks.connectApiUsed, "no overload was tried")
            assertEquals(0, stopped, "a refusal is not a connect stop")
            assertFalse(asked, "the device check comes after the owner check")
        }
    }

    @Test
    fun `a VM error from the owner check goes on and opens nothing`() {
        owned = { throw OutOfMemoryError("owner check") }
        assertThrows(OutOfMemoryError::class.java) { connect() }
        assertNull(DriverHooks.connectApiUsed)
        assertEquals(0, stopped)
    }
}
