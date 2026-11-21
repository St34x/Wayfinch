// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import java.util.Locale

/** The log lines of the widget run (spec widget-v1 section 8): writes, the heartbeat and inbound frames with hex. */
internal object WidgetLines {
    private const val HEARTBEAT = 12

    fun side(left: Boolean): String = if (left) "L" else "R"

    fun tx(
        serviceId: Int,
        payload: ByteArray,
        left: Boolean,
        magic: Long,
    ): String =
        String.format(
            Locale.ROOT,
            "widget_tx svc=0x%02X cmd=%d len=%d arm=%s magic=%d",
            serviceId,
            FieldOne.command(payload),
            payload.size,
            side(left),
            magic,
        )

    fun beat(state: String): String =
        String.format(Locale.ROOT, "widget_tx svc=0x%02X cmd=%d arm=R hb=%s", WidgetFrames.HUB, HEARTBEAT, state)

    fun rx(
        serviceId: Int,
        command: Int,
        payload: ByteArray,
        left: Boolean,
    ): String {
        val hex = payload.joinToString("") { String.format(Locale.ROOT, "%02X", it) }
        return String.format(
            Locale.ROOT,
            "widget_rx svc=0x%02X cmd=%d len=%d arm=%s hex=%s",
            serviceId,
            command,
            payload.size,
            side(left),
            hex,
        )
    }
}
