// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context

/** Release: no log ring in the build yet (T1.387 moves it to main), so the service and link lines go nowhere. */
internal object RingEvents {
    val sink: (Context) -> RingSink = { RingSink { _, _, _ -> } }
}
