// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import app.hudcompanion.moduleapi.glance.glanceErrors
import app.hudcompanion.moduleapi.widget.widgetErrors

/**
 * Checks [manifest] against every manifest rule and returns all the errors found, empty when it is valid. Pure: no
 * state, no I/O, same answer every time, for any text (every length is capped before a pattern runs). The rules:
 * - `id` is 2-32 characters `[a-z][a-z0-9-]` and no name of another company or product is written in it, also split
 *   by `-`, `_`, `.` or a space, in any case;
 * - `version` is a semantic version of at most 64 characters, with at most 9 digits in a core number;
 * - `regions` never holds [Region.SYSTEM]; `input` never holds a [ReservedInput];
 * - `networkHosts` are exact lower-case ASCII public host names (see [hostRule]);
 * - `reads` are broker ids ([BrokerIds.ALL]); `refreshS` fits `batteryClass`: none for [BatteryClass.EVENT], at least
 *   [MIN_PERIODIC_REFRESH_S] for [BatteryClass.PERIODIC], above 0 for the others when given;
 * - every declared permission, host and read has a reason key and no reason key lacks its declaration;
 * - `attributionUrl`, when present, is an `https` URL with a public host (see [isHttpsUrl]); `requires` never names
 *   the module itself or twice;
 * - the display keys are not blank and no text is over 128 characters; no list names an entry twice; `skills` are
 *   lower-case identifiers outside [RESERVED_SKILLS]; `serverCounterpart` is the module's own id or null (that two
 *   modules do not share a skill is the registry's check, T1.155c);
 * - `glances` (see [glanceErrors]): each kind is `<name>.<name>` in the module's own namespace (`battery` and `link`
 *   are the `dashboard`'s), no kind twice, `minIntervalS` at least 30 and, for a periodic module, at least `refreshS`;
 *   only an event or periodic module may declare any;
 * - `widget` (see [widgetErrors]), when declared: its `nameKey` is not blank and not over 128 characters.
 *
 * The [ManifestError.value] of every error is cut to the first [MAX_TEXT] characters, so a huge field cannot fill the
 * result.
 */
public fun validate(manifest: ModuleManifest): List<ManifestError> =
    allErrors(manifest).map { it.copy(value = it.value.take(MAX_TEXT)) }

private fun allErrors(manifest: ModuleManifest): List<ManifestError> =
    identityErrors(manifest) +
        surfaceErrors(manifest) +
        hostErrors(manifest) +
        dataErrors(manifest) +
        reasonErrors(manifest) +
        linkErrors(manifest) +
        fieldErrors(manifest) +
        glanceErrors(manifest) +
        widgetErrors(manifest)

private fun surfaceErrors(m: ModuleManifest): List<ManifestError> {
    val reserved = ReservedInput.entries.map { it.wire }.toSet()
    val system = ManifestError(ManifestRule.REGION_SYSTEM, "regions", "system")
    val regions = if (Region.SYSTEM in m.regions) listOf(system) else emptyList()
    val inputs = m.input.filter { it.trim().lowercase() in reserved }
    return regions + inputs.map { ManifestError(ManifestRule.INPUT_RESERVED, "input", it) }
}

private fun hostErrors(m: ModuleManifest): List<ManifestError> =
    m.networkHosts.mapNotNull { host -> hostRule(host)?.let { ManifestError(it, "networkHosts", host) } }

private fun dataErrors(m: ModuleManifest): List<ManifestError> {
    val unknown = m.reads.filter { it !in BrokerIds.ALL }
    return unknown.map { ManifestError(ManifestRule.READ_UNKNOWN, "reads", it) } + listOfNotNull(refreshError(m))
}

private fun reasonErrors(m: ModuleManifest): List<ManifestError> =
    reasonKeyErrors("permissionReasonKeys", m.permissions, m.permissionReasonKeys) +
        reasonKeyErrors("hostReasonKeys", m.networkHosts, m.hostReasonKeys) +
        reasonKeyErrors("readReasonKeys", m.reads, m.readReasonKeys)

private fun reasonKeyErrors(
    field: String,
    declared: List<String>,
    keys: Map<String, String>,
): List<ManifestError> {
    val missing = declared.distinct().filter { keys[it].isNullOrBlank() }
    val undeclared = keys.keys.filter { it !in declared }
    return missing.map { ManifestError(ManifestRule.REASON_MISSING, field, it) } +
        undeclared.map { ManifestError(ManifestRule.REASON_UNDECLARED, field, it) }
}

private fun linkErrors(m: ModuleManifest): List<ManifestError> {
    val errors = mutableListOf<ManifestError>()
    val url = m.attributionUrl
    if (url != null && !isHttpsUrl(url)) {
        errors += ManifestError(ManifestRule.ATTRIBUTION_URL_REFUSED, "attributionUrl", url)
    }
    if (m.id in m.requires) errors += ManifestError(ManifestRule.REQUIRES_SELF, "requires", m.id)
    val counts = m.requires.groupingBy { it }.eachCount()
    val repeated = counts.filterValues { it > 1 }.keys
    return errors + repeated.map { ManifestError(ManifestRule.REQUIRES_DUPLICATE, "requires", it) }
}
