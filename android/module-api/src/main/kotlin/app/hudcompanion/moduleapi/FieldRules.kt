// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

/** The longest display key, category, permission, input or reason text a manifest may carry; longer is refused. */
internal const val MAX_TEXT: Int = 128
private const val MAX_SKILL = 32
private val SKILL = Regex("[a-z][a-z0-9-]{1,31}")

/** The text, skill, counterpart and duplicate rules, over fields that no other rule looks at. */
internal fun fieldErrors(m: ModuleManifest): List<ManifestError> =
    textErrors(m) + skillErrors(m) + counterpartErrors(m) + duplicateErrors(m)

private fun textErrors(m: ModuleManifest): List<ManifestError> {
    val required =
        listOf("nameKey" to m.nameKey, "summaryKey" to m.summaryKey, "iconKey" to m.iconKey, "category" to m.category)
    val optional = listOf("privacyNoteKey" to m.privacyNoteKey, "attributionKey" to m.attributionKey)
    val reasons = listOf(m.permissionReasonKeys, m.hostReasonKeys, m.readReasonKeys)
    val texts =
        required + optional.mapNotNull { (field, text) -> text?.let { field to it } } +
            m.permissions.map { "permissions" to it } + m.input.map { "input" to it } +
            reasons.flatMap { map -> map.values.map { "reasonKeys" to it } }
    val blank = required.filter { (_, text) -> text.isBlank() }
    val long = texts.filter { (_, text) -> text.length > MAX_TEXT }
    return blank.map { (field, text) -> ManifestError(ManifestRule.FIELD_BLANK, field, text) } +
        long.map { (field, text) -> ManifestError(ManifestRule.FIELD_TOO_LONG, field, text) }
}

private fun skillErrors(m: ModuleManifest): List<ManifestError> =
    m.skills.mapNotNull { skill ->
        val rule =
            when {
                skill.length > MAX_SKILL || !SKILL.matches(skill) -> ManifestRule.SKILL_FORMAT
                skill in RESERVED_SKILLS -> ManifestRule.SKILL_RESERVED
                else -> null
            }
        rule?.let { ManifestError(it, "skills", skill) }
    }

/** The `refreshS` rule that fits `batteryClass`, or null. */
internal fun refreshError(m: ModuleManifest): ManifestError? {
    val refresh = m.refreshS
    val rule =
        when (m.batteryClass) {
            BatteryClass.EVENT -> ManifestRule.REFRESH_ON_EVENT.takeIf { refresh != null }
            BatteryClass.PERIODIC -> periodicRule(refresh)
            BatteryClass.ACTIVE, BatteryClass.STREAMING -> notPositive(refresh)
        }
    return rule?.let { ManifestError(it, "refreshS", refresh.toString()) }
}

private fun notPositive(refresh: Int?): ManifestRule? =
    ManifestRule.REFRESH_NOT_POSITIVE.takeIf { refresh != null && refresh <= 0 }

private fun periodicRule(refresh: Int?): ManifestRule? =
    when {
        refresh == null -> ManifestRule.REFRESH_MISSING
        refresh < MIN_PERIODIC_REFRESH_S -> ManifestRule.REFRESH_TOO_FAST
        else -> null
    }

private fun counterpartErrors(m: ModuleManifest): List<ManifestError> {
    val other = m.serverCounterpart?.takeIf { it != m.id }
    val rule = ManifestRule.SERVER_COUNTERPART_MISMATCH
    return listOfNotNull(other?.let { ManifestError(rule, "serverCounterpart", it) })
}

private fun duplicateErrors(m: ModuleManifest): List<ManifestError> {
    val lists =
        mapOf(
            "permissions" to m.permissions,
            "reads" to m.reads,
            "networkHosts" to m.networkHosts,
            "regions" to m.regions.map { it.name },
            "input" to m.input,
            "skills" to m.skills,
        )
    return lists.flatMap { (field, entries) ->
        val counts = entries.groupingBy { it }.eachCount()
        counts.filterValues { it > 1 }.keys.map { ManifestError(ManifestRule.LIST_DUPLICATE, field, it) }
    }
}
