// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.glance.GlancePort
import app.hudcompanion.moduleapi.glance.GlanceRefusedException
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.moduleapi.glance.declaresGlance
import java.util.concurrent.atomic.AtomicReference

/**
 * The [GlancePort] the host gives one module (SEC S5/S6): [publish] refuses an undeclared kind, swaps the newest value
 * into an atomic map and returns. It takes no lock, waits on no thread and does no I/O, so a publish from inside the
 * revocation lock (step 5: `TodoBook.wipe` -> listeners -> `TodoModule.refresh`) cannot stall the wipe. The thread that
 * owns the glance hub calls [drainTo] with the hub's port of the module; the newest value per kind wins (the hub
 * coalesces the same way).
 */
public class GlanceMailbox(
    private val manifest: ModuleManifest,
) : GlancePort {
    private val waiting = AtomicReference<Map<String, GlanceValue?>>(emptyMap())

    override fun publish(
        kind: String,
        value: GlanceValue?,
    ) {
        if (!declaresGlance(manifest, kind)) throw GlanceRefusedException(kind)
        waiting.updateAndGet { it + (kind to value) }
    }

    /** Hands every waiting value to [port] on the caller's thread, oldest kind first, and forgets them. */
    public fun drainTo(port: GlancePort) {
        waiting.getAndSet(emptyMap()).forEach { (kind, value) -> port.publish(kind, value) }
    }
}
