// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import app.hudcompanion.moduleapi.glance.GlanceClass
import app.hudcompanion.moduleapi.glance.GlanceSpec

/** A glance spec that passes every glance rule of [VALID] (periodic, `refreshS` 3600); a row changes one thing. */
internal fun glance(
    kind: String = "weather.temperature",
    minIntervalS: Int = 3600,
    nameKey: String = "glance_weather_temperature",
): GlanceSpec = GlanceSpec(kind, GlanceClass.SHORT, nameKey, minIntervalS)

/** [VALID] declaring these glances. */
internal fun withGlances(vararg glances: GlanceSpec): ModuleManifest = VALID.copy(glances = glances.toList())

/** An event module (no timer) with the given id declaring these glances, as the `dashboard` or a `battery` id would. */
internal fun eventModule(
    id: String,
    vararg glances: GlanceSpec,
): ModuleManifest = VALID.copy(id = id, batteryClass = BatteryClass.EVENT, refreshS = null, glances = glances.toList())
