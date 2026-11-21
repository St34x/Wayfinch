// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.glasses.page.PageOutcome

/**
 * The page-up evidence of one page change. The driver reports no completion of a rebuild, so the owner takes the
 * moment the create frame (hub service `0xE0`, command 0 or 7) of that change passed the gate: frames leave in order,
 * so a mic-on frame sent after it cannot be cut by that rebuild. Two things must both have happened, in either order
 * (the frame may pass the gate before the page call returns): the call returned [PageOutcome.Sent] and the frame was
 * seen. [settle] runs once, outside the lock.
 */
internal class PageUpTracker(
    private val settle: () -> Unit,
) {
    private var armed = false
    private var created = false
    private var sent = false

    /** Before a [GlassesPort.declare] or [GlassesPort.relayout] call. */
    @Synchronized
    fun begin() {
        armed = true
        created = false
        sent = false
    }

    /** After that call returned; anything but Sent means no frame follows. */
    fun returned(outcome: PageOutcome) {
        if (outcome == PageOutcome.Sent) fire { sent = true } else cancel()
    }

    /** A frame the gate allowed: [command] is its field-1 command. */
    fun frame(command: Int) = fire { if (command in CREATE_COMMANDS) created = true }

    @Synchronized
    fun cancel() {
        armed = false
    }

    private fun fire(update: () -> Unit) {
        val done =
            synchronized(this) {
                if (armed) update()
                (armed && created && sent).also { if (it) armed = false }
            }
        if (done) settle()
    }

    private companion object {
        val CREATE_COMMANDS = setOf(0, 7)
    }
}
