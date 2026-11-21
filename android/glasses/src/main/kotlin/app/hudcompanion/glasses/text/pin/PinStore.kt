// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.pin

import android.content.SharedPreferences

/** The two arm addresses of the glasses the app is pinned to. */
internal data class ArmPair(
    val left: String,
    val right: String,
) {
    fun has(address: String?): Boolean = address != null && (address == left || address == right)
}

/** What the pin store holds. [Unreadable] (unreadable, half-written or malformed) never reads as [None]. */
internal sealed interface PinRead {
    data object None : PinRead

    data class Pinned(
        val pair: ArmPair,
    ) : PinRead

    data object Unreadable : PinRead
}

/** Storage of the pinned pair. */
internal interface PinStore {
    fun read(): PinRead

    /** Stores both addresses of [pair] in one commit; false when the store did not take it. */
    fun write(pair: ArmPair): Boolean

    /** Drops both addresses in one commit; false when the store did not take it (the pin may still be in place). */
    fun clear(): Boolean
}

/**
 * The pin in app-private shared preferences (credential-encrypted storage, the default of an app context). Both keys or
 * neither: one key alone, a value that is not an address, or any failure to read gives [PinRead.Unreadable]. A write
 * and a clear change both keys in one edit and one `commit`, and report its result; a store that throws took nothing.
 */
internal class PrefsPinStore(
    private val open: () -> SharedPreferences,
) : PinStore {
    @Suppress("TooGenericExceptionCaught") // any failure to read is fail closed; VM errors go on
    override fun read(): PinRead =
        try {
            decode(open())
        } catch (e: VirtualMachineError) {
            throw e
        } catch (_: Throwable) {
            PinRead.Unreadable
        }

    private fun decode(prefs: SharedPreferences): PinRead {
        val left = prefs.getString(LEFT, null)
        val right = prefs.getString(RIGHT, null)
        return when {
            left == null && right == null -> PinRead.None
            left == null || right == null -> PinRead.Unreadable
            ADDRESS.matches(left) && ADDRESS.matches(right) -> PinRead.Pinned(ArmPair(left, right))
            else -> PinRead.Unreadable
        }
    }

    override fun write(pair: ArmPair): Boolean = committed { putString(LEFT, pair.left).putString(RIGHT, pair.right) }

    override fun clear(): Boolean = committed { remove(LEFT).remove(RIGHT) }

    @Suppress("TooGenericExceptionCaught") // a store that throws took nothing: false; VM errors go on
    private fun committed(change: SharedPreferences.Editor.() -> SharedPreferences.Editor): Boolean =
        try {
            open().edit().change().commit()
        } catch (e: VirtualMachineError) {
            throw e
        } catch (_: Throwable) {
            false
        }

    internal companion object {
        const val FILE = "glasses_pin"
        const val LEFT = "left"
        const val RIGHT = "right"
        private val ADDRESS = Regex("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}")
    }
}
