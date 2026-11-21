// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/** What [WidgetRun] needs from its adapter, read at the moment of each step. */
internal interface WidgetHost {
    /** The settings keys of the experiment (read at S1 and for each inbound command 3). */
    fun choice(): WidgetChoice

    /** This adapter owns a CONNECTED link whose pin store took its write. */
    fun linkUp(): Boolean

    /** One frame to one arm through the driver (its gate decides); nothing when the link is not up. */
    fun write(
        serviceId: Int,
        payload: ByteArray,
        left: Boolean,
    )

    fun nextMagic(): Int

    fun heartbeat(): ByteArray

    /** One widget log line (hex kept, addresses masked). */
    fun line(text: String)

    /** The app's entry list and the widget order (read at S2; a tick report removes an entry). */
    val entries: WidgetEntries

    /** WEATHER-PHONE: the app's latest weather for the left panel, read when its frame is built (null: none). */
    fun weather(): DashWeather? = DashboardWeather.latest
}
