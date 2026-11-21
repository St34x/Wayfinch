// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.widget

import app.hudcompanion.moduleapi.MAX_TEXT
import app.hudcompanion.moduleapi.ManifestError
import app.hudcompanion.moduleapi.ManifestRule
import app.hudcompanion.moduleapi.ModuleManifest

/**
 * The `widget` surface of a manifest: the module supplies a card view and a full view ([Widget]). [nameKey] is the
 * string-resource key of the name the card editor shows. A manifest without it (`widget` is null) cannot register a
 * widget; declaring it grants nothing else.
 */
public data class WidgetSpec(
    public val nameKey: String,
)

/** True when this manifest declares the `widget` surface: the only manifests whose module may register a widget. */
public fun declaresWidget(manifest: ModuleManifest): Boolean = manifest.widget != null

/** The widget rules of the manifest: the name key is not blank and not over [MAX_TEXT] characters. */
internal fun widgetErrors(m: ModuleManifest): List<ManifestError> {
    val key = m.widget?.nameKey ?: return emptyList()
    val blank = ManifestError(ManifestRule.FIELD_BLANK, "widget.nameKey", key)
    val long = ManifestError(ManifestRule.FIELD_TOO_LONG, "widget.nameKey", key)
    return listOfNotNull(blank.takeIf { key.isBlank() }, long.takeIf { key.length > MAX_TEXT })
}
