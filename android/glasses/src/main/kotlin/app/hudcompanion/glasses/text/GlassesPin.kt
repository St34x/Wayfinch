// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.content.Context
import app.hudcompanion.glasses.text.pin.PinRead
import app.hudcompanion.glasses.text.pin.PinStore
import app.hudcompanion.glasses.text.pin.PrefsPinStore

/**
 * Whether the app holds a glasses pin (T1.386a: Settings > Glasses shows the Forget card only with one, Home reads the
 * pairing state from it). Read only: it never writes, changes or clears the pin, and it builds no adapter, so it
 * touches no driver hook or gate. Nothing of the pin leaves here but this yes or no.
 */
public object GlassesPin {
    /** True when a pin is stored in app-private storage of [context]; see [isStored] for an unreadable store. */
    public fun stored(context: Context): Boolean =
        isStored(PrefsPinStore { context.applicationContext.getSharedPreferences(PrefsPinStore.FILE, 0) })

    /**
     * True for a pin and for a store that cannot be read: something is kept there that "Forget glasses" can clear, and
     * the adapter connects nothing while it stays unreadable (fail closed), so the screen must not read "no glasses
     * paired". Only an empty store (neither key) is false.
     */
    internal fun isStored(store: PinStore): Boolean = store.read() != PinRead.None
}
