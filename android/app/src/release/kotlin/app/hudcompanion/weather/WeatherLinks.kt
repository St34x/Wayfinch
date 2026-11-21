// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import android.content.Context
import app.hudcompanion.hermeslink.link.HermesLink

/** Release: no link screen yet (T1.25 / T1.37a, as `LinkSessions`), so the weather lane has no link: `offline`. */
internal object WeatherLinks {
    val of: (Context) -> () -> HermesLink? = { { null } }
}
