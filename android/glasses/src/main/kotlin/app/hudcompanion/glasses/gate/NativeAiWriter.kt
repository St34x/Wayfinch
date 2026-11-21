// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.sgcs.G2
import java.lang.reflect.InvocationTargetException

/** The write side of the driver's Even AI path: one `0x07` payload; it still passes the installed frame gate. */
internal fun interface NativeAiWriter {
    fun write(payload: ByteArray)
}

/**
 * [NativeAiWriter] on the vendored driver: the driver's own `sendEvenAICommand` (private, so no hunk in `G2.kt`), read
 * by name like the two GATT callbacks in `G2TextDriver`. It builds the packets through `buildPackets`, so the gate
 * [app.hudcompanion.g2driver.DriverHooks.gate] decides again for every frame and a denied one builds no packet.
 * `GateInstallSourceTest` checks the name against the driver source; a missing method throws here, at construction,
 * after the gate and the veto are set, so nothing connects (fail closed). R8 would rename it; nothing minifies today.
 */
internal class G2NativeAiWriter(
    private val g2: G2,
) : NativeAiWriter {
    private val method =
        G2::class.java
            .getDeclaredMethod(SEND, ByteArray::class.java)
            .apply { isAccessible = true }

    override fun write(payload: ByteArray) {
        try {
            method.invoke(g2, payload)
        } catch (e: InvocationTargetException) {
            throw e.cause ?: e
        }
    }

    private companion object {
        const val SEND = "sendEvenAICommand"
    }
}
