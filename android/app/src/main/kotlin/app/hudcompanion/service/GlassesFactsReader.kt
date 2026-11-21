// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.bluetooth.BluetoothManager
import android.content.Context
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesFacts
import app.hudcompanion.state.PairFailure

/**
 * Reads the facts [app.hudcompanion.state.deriveGlassesState] needs, all fresh and none stored (P-06): the stored
 * pin (T1.386a, the real answer of the controller), the link and glasses wishes, the Nearby permission, the adapter
 * and the driver state. A first connect that ended in `ERROR` with no pin is the held first-pairing failure (G8); the
 * pin write refusal (G7) has no signal of its own yet, so it reads as G8 too. In case and the glasses' charging flag
 * come from the link notification's reading ([CaseWatch]: the `0x81` caseInfo and settings field 13). Main thread.
 */
internal object GlassesFactsReader {
    fun read(
        context: Context,
        glasses: GlassesController,
        battery: BatteryPill = BatteryPill.None,
    ): GlassesFacts {
        val pin = glasses.pinStored
        val driver = glasses.state.value
        return GlassesFacts(
            pinStored = pin,
            linkWish = LinkWish(context).wanted,
            glassesWish = GlassesWish(context).wanted,
            permissionGranted = GlassesOwner.granted(context),
            adapterOn = adapterOn(context),
            driver = driver,
            pairFailure = PairFailure.CONNECT_FAILED.takeIf { !pin && driver == GlassesTextState.ERROR },
            battery = battery,
        ).withCase(LinkBattery.reading)
    }

    private fun adapterOn(context: Context): Boolean =
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }
            .getOrDefault(false)
}
