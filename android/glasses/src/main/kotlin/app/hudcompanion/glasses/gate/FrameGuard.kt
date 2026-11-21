// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import java.util.Locale

/**
 * [line] is `ALLOW|DENY svc=0xNN cmd=N bytes=N`: never payload bytes. cmd is -1 when no command could be read, and for
 * a service id outside 0..255 (svc then shows its low byte), so such a line never reads as a listed row.
 */
public data class GuardDecision(
    val allowed: Boolean,
    val line: String,
)

/**
 * The frame gate of the G2 driver: decides per frame on (service id, field-1 command), for the mic, Even AI,
 * dashboard-widget, display-settings and dashboard-layout rows also on the payload ([MicRow], [NativeAiRow],
 * [WidgetRow], [SettingsRow], [LayoutRow]), and denies everything not listed. The notification services `0x04`,
 * `0xC4` and `0xC5` are decided by [NotifyRow] alone (the file services carry no protobuf command). One policy, no
 * mode switch and no second table.
 */
public class FrameGuard {
    public fun decide(
        serviceId: Int,
        payload: ByteArray,
    ): GuardDecision {
        val inRange = serviceId in 0..MAX_SERVICE
        val cmd = if (inRange) FieldOne.command(payload) else NO_COMMAND
        val listed = inRange && (serviceId in NotifyRow.SERVICES || cmd in ALLOWED[serviceId].orEmpty())
        val allowed = listed && payloadAdmitted(serviceId, cmd, payload)
        val verdict = if (allowed) "ALLOW" else "DENY"
        val shown = serviceId and MAX_SERVICE // an id outside 0..255 still prints as two hex digits
        val line = String.format(Locale.ROOT, "%s svc=0x%02X cmd=%d bytes=%d", verdict, shown, cmd, payload.size)
        return GuardDecision(allowed, line)
    }

    private fun payloadAdmitted(
        serviceId: Int,
        cmd: Int,
        payload: ByteArray,
    ): Boolean =
        MicRow.admits(serviceId, cmd, payload) &&
            NativeAiRow.admits(serviceId, cmd, payload) &&
            WidgetRow.admits(serviceId, cmd, payload) &&
            SettingsRow.admits(serviceId, cmd, payload) &&
            LayoutRow.admits(serviceId, cmd, payload) &&
            NotifyRow.admits(serviceId, cmd, payload)

    public companion object {
        private const val MAX_SERVICE = 0xFF
        private const val NO_COMMAND = -1

        /**
         * The only rows that pass: service id -> command ids; `0xE0:15` also needs [MicRow], `0x07` [NativeAiRow],
         * `0x01` and `0x0C` [WidgetRow] (the widget experiment, spec widget-v1: the prelude, the settings with a widget
         * order of known types, the answer, a list of 1-20 entries, each byte-exact, plus the weather push of
         * WEATHER-PHONE; nothing else), `0x09:1` [SettingsRow], `0x1F:0` [LayoutRow] (the read-only dashboard-layout
         * info request, byte-exact; every other `0x1F` command denied: row WIDGET-LAYOUT-PROBE).
         */
        public val ALLOWED: Map<Int, Set<Int>> =
            mapOf(
                0x80 to setOf(4, 5, 128, 14), // AUTHENTICATION, PIPE_ROLE_CHANGE, TIME_SYNC, BASE_CONN_HEART_BEAT
                0x09 to setOf(1, 2), // DEVICE_RECEIVE_INFO (one display setting, T1.462), DEVICE_RECEIVE_REQUEST (read)
                0xE0 to setOf(0, 3, 5, 7, 9, 12, 15), // hub: page, image, update/rebuild/shutdown, heartbeat, mic
                NativeAiRow.SERVICE to NativeAiRow.COMMANDS, // Even AI CTRL, ASK, ANALYSE, REPLY, PROMPT, HEARTBEAT
                WidgetFrames.DASHBOARD to WidgetRow.DASHBOARD_COMMANDS, // dashboard Dashboard_Receive, APP_RECEIVE
                WidgetFrames.QUICKLIST to WidgetRow.QUICKLIST_COMMANDS, // quick list MULT_ITEMS
                LayoutFrames.SERVICE to LayoutRow.COMMANDS, // dashboard layout APP_REQUEST_PB_FILE_INFO only
            )

        /** Rows denied by name: forbidden commands of allowed services, and rows the driver sends after auth. */
        public val DENIED_COMMANDS: Map<Int, Set<Int>> =
            mapOf(
                0x80 to setOf(6), // RING_CONNECT_INFO
                0xE0 to setOf(19), // IMU_CONTROL
                0x10 to setOf(1), // ONBOARDING CONFIG: sent after auth in every hardware run, dropped there
                0x0D to setOf(0), // gesture control lifecycle: same
                NativeAiRow.SERVICE to NativeAiRow.DENIED, // Even AI SKILL, CONFIG (the "Hey Even" off switch)
            )

        /** Services denied whole: menu, navigation, hub control. */
        public val DENIED_SERVICES: Set<Int> = setOf(0x03, 0x08, 0x81)

        /** Every service id the guard knows: allowed, partly denied, denied whole or decided by [NotifyRow]. */
        public val CLASSIFIED_SERVICES: Set<Int> =
            ALLOWED.keys + DENIED_COMMANDS.keys + DENIED_SERVICES + NotifyRow.SERVICES
    }
}
