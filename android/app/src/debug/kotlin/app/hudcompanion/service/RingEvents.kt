// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context
import app.hudcompanion.debug.LogRing
import app.hudcompanion.debug.RING_FILE
import app.hudcompanion.debug.recordService
import java.io.File

/**
 * Debug and prototype builds (T1.377b): the service and link ring lines go to the log ring file of the app, which
 * "Export logs" bundles. Release has no ring yet (T1.387 moves it to main) and writes nothing.
 */
internal object RingEvents {
    fun sink(app: Context): RingSink = sinkFor(File(app.filesDir, RING_FILE))

    fun sinkFor(file: File): RingSink = RingSink { kind, code, at -> LogRing(file).recordService(kind, code, at) }
}
