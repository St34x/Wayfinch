// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import android.content.Context
import app.hudcompanion.conversation.ChatEntry
import app.hudcompanion.hermeslink.link.HermesLink
import app.hudcompanion.hermeslink.link.LinkEntry

/**
 * The weather lane's link in the debug and prototype builds (WEATHER-PHONE, T1.339 A8: app main never names the link
 * owner): the owner's `link()`, asked only after the chat entry, as the chat's own link (AC-3: its wipe hook comes
 * before the link's first start). [LinkWeatherSource] calls it off the main thread.
 */
internal object WeatherLinks {
    val of: (Context) -> () -> HermesLink? = { app -> { ChatEntry.first(app) { LinkEntry.get(app).link() } } }
}
