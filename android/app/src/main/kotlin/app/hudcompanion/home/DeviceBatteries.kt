// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.home

import app.hudcompanion.glasses.port.GlassesEvent
import app.hudcompanion.moduleapi.BrokerIds
import app.hudcompanion.moduleapi.glance.GlancePort
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.moduleapi.glance.GlyphId
import app.hudcompanion.service.LinkBattery

/**
 * The battery levels of the glasses side, one entry per device id (`g2` only in v1; the ring `r1` is absent, the ring
 * relay sends no battery). The `g2` entry is the `battery.glasses` glance, published through [glances] (the dashboard's
 * hub port) only when it changes: the text `nn%` with a level glyph (the face draws `G nn %`), the charging glyph
 * while charging, null (the slot's empty form) for an unknown level. Every change of any entry reports both values to
 * [report], the T1.345 notification ([NOTIFICATION]); a value for another id is kept and changes nothing on Home. One
 * thread (the runner's).
 */
internal class DeviceBatteries(
    private val glances: GlancePort,
    private val report: (g2: Int?, r1: Int?) -> Unit,
) {
    /** One device's reading: [percent] in 0..100 or null (unknown), [charging] as the driver said. */
    data class Level(
        val percent: Int?,
        val charging: Boolean,
    )

    private val levels = HashMap<String, Level>()

    /** The glasses battery in percent, null when unknown (the `batteryPercent` of the Home scheduler). */
    val g2: Int? get() = levels[G2]?.percent

    /** The kept reading of [device], null before its first one. */
    fun level(device: String): Level? = levels[device]

    /** A battery event of the port: stored under its device id; a changed `g2` entry is published. */
    fun onBattery(event: GlassesEvent.Battery) {
        val level = Level(event.level?.takeIf { it in 0..FULL }, event.charging)
        if (levels.put(event.device, level) == level) return
        if (event.device == G2) glances.publish(BrokerIds.BATTERY_GLASSES, glanceOf(level))
        report(levels[G2]?.percent, levels[R1]?.percent)
    }

    companion object {
        const val G2 = "g2"
        const val R1 = "r1"
        private const val FULL = 100
        private const val STEP = 20

        private val GLYPHS =
            listOf(GlyphId.BATTERY_0, GlyphId.BATTERY_1, GlyphId.BATTERY_2, GlyphId.BATTERY_3, GlyphId.BATTERY_4)

        /** The production [report]: the link notification's reading keeps its `connected` flag. */
        val NOTIFICATION: (Int?, Int?) -> Unit =
            { g2, r1 -> LinkBattery.report(LinkBattery.reading.copy(g2 = g2, r1 = r1)) }

        /** The glance of [level]: `BATTERY_0` below 20 % up to `BATTERY_4` from 80 %, `CHARGING` while charging. */
        fun glanceOf(level: Level): GlanceValue? {
            val percent = level.percent ?: return null
            val glyph = if (level.charging) GlyphId.CHARGING else GLYPHS[minOf(percent / STEP, GLYPHS.lastIndex)]
            return GlanceValue(glyph, "$percent%")
        }
    }
}
