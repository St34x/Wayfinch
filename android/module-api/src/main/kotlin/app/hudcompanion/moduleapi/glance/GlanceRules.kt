// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.glance

import app.hudcompanion.moduleapi.BatteryClass
import app.hudcompanion.moduleapi.MAX_TEXT
import app.hudcompanion.moduleapi.ManifestError
import app.hudcompanion.moduleapi.ManifestRule
import app.hudcompanion.moduleapi.ModuleManifest

private const val MAX_KIND = 57
private val NAME = Regex("[a-z][a-z0-9-]{0,23}")

/** Kind namespaces the core owns, each with the one module that may declare kinds in it. */
internal val CORE_GLANCE_NAMESPACES: Map<String, String> = mapOf("battery" to "dashboard", "link" to "dashboard")

/** The glance rules over `glances`; the length of a kind is checked before its pattern runs. */
internal fun glanceErrors(m: ModuleManifest): List<ManifestError> =
    m.glances.flatMap { spec -> kindErrors(m, spec) + intervalErrors(m, spec) + nameKeyErrors(spec) } +
        duplicateKindErrors(m) + classErrors(m)

private fun kindErrors(
    m: ModuleManifest,
    spec: GlanceSpec,
): List<ManifestError> {
    val kind = spec.kind
    val dot = kind.indexOf('.')
    val shaped = kind.length <= MAX_KIND && dot > 0 && NAME.matches(kind.substring(dot + 1))
    val format = ManifestError(ManifestRule.GLANCE_KIND_FORMAT, "glances", kind).takeUnless { shaped }
    val space = kind.take(dot.coerceAtLeast(0))
    val owner = CORE_GLANCE_NAMESPACES[space] ?: space
    val outside = ManifestError(ManifestRule.GLANCE_KIND_NAMESPACE, "glances", kind)
    return listOfNotNull(format, outside.takeIf { dot > 0 && owner != m.id })
}

private fun intervalErrors(
    m: ModuleManifest,
    spec: GlanceSpec,
): List<ManifestError> {
    val every = spec.minIntervalS
    val tooFast = ManifestError(ManifestRule.GLANCE_INTERVAL_TOO_FAST, "glances", every.toString())
    val belowRefresh = ManifestError(ManifestRule.GLANCE_BELOW_REFRESH, "glances", every.toString())
    val refresh = m.refreshS
    val slow = m.batteryClass == BatteryClass.PERIODIC && refresh != null && every < refresh
    return listOfNotNull(
        tooFast.takeIf { every < MIN_GLANCE_INTERVAL_S },
        belowRefresh.takeIf { slow },
    )
}

private fun nameKeyErrors(spec: GlanceSpec): List<ManifestError> {
    val key = spec.nameKey
    val blank = ManifestError(ManifestRule.FIELD_BLANK, "glances.nameKey", key)
    val long = ManifestError(ManifestRule.FIELD_TOO_LONG, "glances.nameKey", key)
    return listOfNotNull(blank.takeIf { key.isBlank() }, long.takeIf { key.length > MAX_TEXT })
}

private fun duplicateKindErrors(m: ModuleManifest): List<ManifestError> {
    val counts = m.glances.groupingBy { it.kind }.eachCount()
    return counts.filterValues { it > 1 }.keys.map { ManifestError(ManifestRule.GLANCE_KIND_DUPLICATE, "glances", it) }
}

/** Only a module that reacts to events or refreshes on a timer may declare glances: the others would drive uploads. */
private fun classErrors(m: ModuleManifest): List<ManifestError> {
    val drives = m.batteryClass == BatteryClass.ACTIVE || m.batteryClass == BatteryClass.STREAMING
    val error = ManifestError(ManifestRule.GLANCE_BATTERY_CLASS, "batteryClass", m.batteryClass.name)
    return listOfNotNull(error.takeIf { drives && m.glances.isNotEmpty() })
}
