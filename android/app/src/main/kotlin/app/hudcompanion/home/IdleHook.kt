// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.home

import app.hudcompanion.glasses.port.G2GlassesPort
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.service.GlassesLines
import app.hudcompanion.state.GlassesControls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The `GlassesOwner.adapterMade` hook of the debug and prototype builds (their process wiring sets it; release never
 * does): each new adapter gets a [G2GlassesPort] on a main scope of its own and an [IdleScreen] that replaces the one
 * before (whose scope is cancelled). Idle is the vendor firmware dashboard (T1.451): no Home page is ever drawn.
 * Called on the main thread by the controller's factory, before the adapter connects, so the event collector is in
 * place before the first `LinkUp`. T1.462: the port is also the one the Home glasses controls write through
 * ([GlassesControls]), and its settings reports go there.
 */
internal fun idleHook(): (G2GlassesText) -> Unit {
    val log = GlassesLines()::line
    var scope: CoroutineScope? = null
    return { adapter ->
        scope?.cancel()
        val next = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
        val port = G2GlassesPort(adapter, next)
        val screen = IdleScreen(port, log)
        IdleScreen.replace(screen)
        next.launch { port.events.collect(screen::onEvent) }
        GlassesControls.log = log
        GlassesControls.port = port
        next.launch { port.settings.collect(GlassesControls::publish) }
    }
}
