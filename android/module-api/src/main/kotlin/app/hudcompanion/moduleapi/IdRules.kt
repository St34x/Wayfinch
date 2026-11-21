// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

private const val MAX_ID = 32
private const val MAX_VERSION = 64
private val IDENTIFIER = Regex("[a-z][a-z0-9-]{1,31}")
private val LONGEST_NAME = NEUTRAL_ID_DENYLIST.maxOf { it.length }

// Numbers of the core of a version have at most 9 digits (they fit an Int). The text is at most MAX_VERSION characters
// long when this runs, so the repeated groups cannot recurse deeper than a few dozen frames.
private val SEMVER =
    Regex(
        "(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})" +
            "(-(0|[1-9][0-9]*|[0-9]*[a-zA-Z-][0-9a-zA-Z-]*)(\\.(0|[1-9][0-9]*|[0-9]*[a-zA-Z-][0-9a-zA-Z-]*))*)?" +
            "(\\+[0-9a-zA-Z-]+(\\.[0-9a-zA-Z-]+)*)?",
    )

/** The id and version rules; each length is checked before its pattern runs. */
internal fun identityErrors(m: ModuleManifest): List<ManifestError> {
    val errors = mutableListOf<ManifestError>()
    if (m.id.length > MAX_ID || !IDENTIFIER.matches(m.id)) errors += ManifestError(ManifestRule.ID_FORMAT, "id", m.id)
    if (writesListedName(m.id)) errors += ManifestError(ManifestRule.ID_NOT_NEUTRAL, "id", m.id)
    val v = m.version
    if (v.length > MAX_VERSION || !SEMVER.matches(v)) {
        errors += ManifestError(ManifestRule.VERSION_NOT_SEMVER, "version", v)
    }
    return errors
}

/** True when some run of adjacent parts of [id] (split at the separators, in lower case) spells a listed name. */
private fun writesListedName(id: String): Boolean {
    val parts = id.lowercase().split("-", "_", ".", " ").filter { it.isNotEmpty() }
    return parts.indices.any { start -> spellsListedName(parts, start) }
}

private fun spellsListedName(
    parts: List<String>,
    start: Int,
): Boolean {
    var run = ""
    var next = start
    while (next < parts.size && run.length <= LONGEST_NAME) {
        run += parts[next++]
        if (run in NEUTRAL_ID_DENYLIST) return true
    }
    return false
}
