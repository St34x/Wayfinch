// SPDX-License-Identifier: Apache-2.0
// Host shim, not upstream code (see UPSTREAM.md, "Host shims").
@file:Suppress("EmptyFunctionBlock", "UnusedParameter") // shim: mirrors the upstream class, empty bodies

package app.hudcompanion.g2driver

import java.util.concurrent.ConcurrentHashMap

/** In-memory key/value store: the driver writes and reads its own keys, nothing is persisted or shared. */
object DeviceStore {
    private val values = ConcurrentHashMap<String, Any>()

    fun get(
        category: String,
        key: String,
    ): Any? = values["$category/$key"]

    fun apply(
        category: String,
        key: String,
        value: Any,
    ) {
        values["$category/$key"] = value
    }
}

/** Forwards microphone audio to [DriverHooks.mic] (null = dropped, nothing is kept here); no other state to re-send. */
class DeviceManager private constructor() {
    fun handleGlassesMicData(
        rawLC3Data: ByteArray,
        frameSize: Int = 40,
    ) {
        DriverHooks.micPacket(rawLC3Data)
    }

    fun sendCurrentState() {}

    companion object {
        private val instance = DeviceManager()

        fun getInstance(): DeviceManager = instance
    }
}
