// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.service.GlassesController
import app.hudcompanion.service.GlassesReconnect
import app.hudcompanion.service.ManualTimer
import app.hudcompanion.service.MemoryWish
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesFacts
import app.hudcompanion.state.PairFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Facts of a paired, connectable phone with the glasses idle; each test changes only what its state needs. */
internal fun pageFacts(
    pin: Boolean = true,
    wish: Boolean = true,
    driver: GlassesTextState = GlassesTextState.DISCONNECTED,
    pairFailure: PairFailure? = null,
) = GlassesFacts(
    pinStored = pin,
    linkWish = true,
    glassesWish = wish,
    permissionGranted = true,
    adapterOn = true,
    driver = driver,
    pairFailure = pairFailure,
)

internal fun low(percent: Int) = BatteryPill.Level(percent, low = true, charging = false)

/**
 * The real [GlassesController] over fake adapters, a stored wish, a manual timer and a pin kept in [pin] (it drops
 * when an adapter's `forget` took, like the real store; [forgetTakes] false plays a store that refuses the delete).
 */
internal class GlassesRig(
    pinned: Boolean = true,
    private val forgetTakes: Boolean = true,
) {
    var pin: Boolean = pinned
        private set
    val adapters = mutableListOf<FakeGlassesText>()
    val wish = MemoryWish()
    private val timer = ManualTimer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var holder: GlassesController
    val glasses: GlassesController

    init {
        val policy = GlassesReconnect({ timer.now }, timer, wish) { holder.attempt() }
        glasses = GlassesController(::adapter, scope, policy) { pin }
        holder = glasses
    }

    private fun adapter(): GlassesText {
        val fake = FakeGlassesText { timer.now }.also { adapters += it }
        return object : GlassesText by fake {
            override fun forget(): Boolean {
                val took = fake.forget() && forgetTakes
                if (took) pin = false
                return took
            }
        }
    }

    fun live(): FakeGlassesText = adapters.last()

    fun calls(adapter: FakeGlassesText) = adapter.calls.map { it.kind }

    fun close() = scope.cancel()
}
