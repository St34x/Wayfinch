// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.widget

import app.hudcompanion.moduleapi.BatteryClass
import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.VALID

/** An event module with this id that declares the `widget` surface (and nothing the widget rules do not look at). */
internal fun widgetModule(
    id: String,
    nameKey: String = "widget_$id",
): ModuleManifest =
    VALID.copy(id = id, batteryClass = BatteryClass.EVENT, refreshS = null, widget = WidgetSpec(nameKey))

/** An event module with this id that does not declare the `widget` surface. */
internal fun plainModule(id: String): ModuleManifest = widgetModule(id).copy(widget = null)
