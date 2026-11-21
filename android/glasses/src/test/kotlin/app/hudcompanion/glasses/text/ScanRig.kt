// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Handler
import android.util.SparseArray
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

/** The inputs of the driver's two address paths: an advert on the scan path, an address store for connectByAddress. */
internal object Adverts {
    /** A device that reports [name] and [address], as a real advertiser chooses both. */
    fun device(
        name: String?,
        address: String,
    ): BluetoothDevice =
        FakeAndroid.of(BluetoothDevice::class.java, listOf("getName()$STRING", "getAddress()$STRING")) { method, _ ->
            if (method == "getName") name else address
        }

    /** What [device] advertises: manufacturer data = the 14-byte [serial], then a 6-byte MAC and a flag (zeros). */
    fun result(
        device: BluetoothDevice,
        serial: String,
    ): ScanResult {
        val data = serial.toByteArray(Charsets.US_ASCII) + ByteArray(MAC_AND_FLAG)
        val sparse = listOf("size()I", "valueAt(I)Ljava/lang/Object;")
        val manufacturer = FakeAndroid.of(SparseArray::class.java, sparse) { m, _ -> if (m == "size") 1 else data }
        val record =
            FakeAndroid.of(ScanRecord::class.java, listOf("getManufacturerSpecificData()Landroid/util/SparseArray;")) {
                _,
                _,
                ->
                manufacturer
            }
        val getters = listOf("getDevice()Landroid/bluetooth/BluetoothDevice;", "getScanRecord()$RECORD")
        return FakeAndroid.of(ScanResult::class.java, getters) { m, _ -> if (m == "getDevice") device else record }
    }

    /** The upper-case hex of the manufacturer data of [result], as the driver's `Discovered:` line prints it. */
    fun hex(serial: String): String =
        (serial.toByteArray(Charsets.US_ASCII) + ByteArray(MAC_AND_FLAG)).joinToString(" ") {
            String.format(java.util.Locale.ROOT, "%02X", it)
        }

    private const val STRING = "Ljava/lang/String;"
    private const val RECORD = "Landroid/bluetooth/le/ScanRecord;"
    private const val MAC_AND_FLAG = 7
}

/** The driver's main-thread handler runs every posted body at once (the scan result is handled on main). */
internal fun DriverRig.postInline() {
    val handler =
        FakeAndroid.of(Handler::class.java, listOf("post(Ljava/lang/Runnable;)Z")) { _, args ->
            (args[0] as Runnable).run()
            true
        }
    setField("mainHandler", handler)
}

/** An enabled Bluetooth adapter whose `getRemoteDevice` gives a device with that address and [name]. */
internal fun DriverRig.adapterOf(name: String) {
    val methods = listOf("isEnabled()Z", "getRemoteDevice(Ljava/lang/String;)Landroid/bluetooth/BluetoothDevice;")
    val adapter =
        FakeAndroid.of(BluetoothAdapter::class.java, methods) { method, args ->
            if (method == "isEnabled") true else Adverts.device(name, args[0] as String)
        }
    setField("bluetoothAdapter", adapter)
}

/** The scan callback that the driver's `startScan` builds (an anonymous class of `G2`; the stub jar cannot scan). */
internal fun DriverRig.scanCallback(): ScanCallback =
    Class
        .forName("app.hudcompanion.g2driver.sgcs.G2\$startScan\$callback\$1")
        .declaredConstructors
        .single()
        .apply { isAccessible = true }
        .newInstance(g2) as ScanCallback

/** A context whose shared preferences are one map: the driver's address store (`G2Prefs`) lives here. */
internal class PrefsContext : ContextWrapper(null) {
    val values = ConcurrentHashMap<String, String>()

    override fun getSharedPreferences(
        name: String?,
        mode: Int,
    ): SharedPreferences =
        proxy(SharedPreferences::class.java) { _, method, args ->
            when (method) {
                "getString" -> values[args[0] as String] ?: args[1]
                "edit" -> editor()
                else -> error("not used by the driver: $method")
            }
        }

    private fun editor(): SharedPreferences.Editor =
        proxy(SharedPreferences.Editor::class.java) { self, method, args ->
            when (method) {
                "putString" -> self.also { values[args[0] as String] = args[1] as String }
                "remove" -> self.also { values.remove(args[0] as String) }
                "commit" -> true
                "apply" -> Unit
                else -> error("not used by the driver: $method")
            }
        }

    private fun <T> proxy(
        type: Class<T>,
        handle: (Any, String, Array<Any?>) -> Any?,
    ): T =
        type.cast(
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { self, method, args ->
                handle(self, method.name, args ?: arrayOfNulls<Any>(0))
            },
        )

    /** The driver's own keys for the address of one arm under a search id (`G2.kt`, `leftGlassAddress`). */
    fun plant(
        id: String,
        left: String,
        right: String,
    ) {
        values["g2_leftGlassAddress:$id"] = left
        values["g2_rightGlassAddress:$id"] = right
    }
}
