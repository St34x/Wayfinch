// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.ModuleManifest

/** What the registry holds for [id], or null for an id it does not know. */
public fun ModuleRegistry.status(id: String): ModuleStatus? = statuses.firstOrNull { it.manifest.id == id }

/**
 * The hosts the core HTTP port may call for modules (our server comes from enrolment): the granted
 * hosts of the modules that are on. Empty after the revocation stop.
 */
public fun ModuleRegistry.allowedHosts(): Set<String> {
    val all = statuses
    return if (revoked) emptySet() else all.filter { it.state.isOn }.flatMap { it.granted.hosts }.toSet()
}

/**
 * The ids of [cards] (the `dashboard.cards` setting, in order, each once) that may be shown: a known module that is on
 * and that [isWidget] accepts. Every other id is skipped with one [skipped] call (id, reason), never an exception.
 */
public fun ModuleRegistry.cardsToShow(
    cards: List<String>,
    isWidget: (ModuleManifest) -> Boolean,
    skipped: (id: String, reason: String) -> Unit,
): List<String> {
    val byId = statuses.associateBy { it.manifest.id }
    val shown = mutableListOf<String>()
    for (id in cards) {
        val status = byId[id]
        val reason =
            when {
                status == null -> "unknown"
                !status.state.isOn -> "off"
                !isWidget(status.manifest) -> "not a widget"
                id in shown -> "repeated"
                else -> null
            }
        if (reason == null) shown += id else skipped(id, reason)
    }
    return shown
}
