// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.HttpPort
import app.hudcompanion.moduleapi.HttpResponse
import app.hudcompanion.moduleapi.Module
import app.hudcompanion.moduleapi.ModuleManifest

/**
 * A copy of [m] that shares no list or map with it: the registry validates and keeps this copy, so a module that
 * changes its own lists (or returns another manifest) after registration changes nothing the registry decided on.
 */
internal fun snapshot(m: ModuleManifest): ModuleManifest =
    m.copy(
        permissions = m.permissions.toList(),
        reads = m.reads.toList(),
        networkHosts = m.networkHosts.toList(),
        regions = m.regions.toList(),
        input = m.input.toList(),
        skills = m.skills.toList(),
        requires = m.requires.toList(),
        permissionReasonKeys = m.permissionReasonKeys.toMap(),
        hostReasonKeys = m.hostReasonKeys.toMap(),
        readReasonKeys = m.readReasonKeys.toMap(),
        glances = m.glances.toList(),
    )

/** What [m] declares that needs consent. */
internal fun declared(m: ModuleManifest): Grant = Grant(m.permissions.toSet(), m.networkHosts.toSet())

/** What [this] holds beyond [other]. */
internal operator fun Grant.minus(other: Grant): Grant = Grant(permissions - other.permissions, hosts - other.hosts)

/** Every module [m] requires is registered and on. */
internal fun requiresOn(
    m: ModuleManifest,
    entries: Map<String, RegistryEntry>,
): Boolean = m.requires.all { entries[it]?.state?.isOn == true }

/** The [HttpPort] side of the core's port: a module gets this view and cannot cast it to the revocable port. */
internal class ModuleHttpView(
    private val core: HttpPort,
) : HttpPort {
    override fun get(
        host: String,
        path: String,
    ): HttpResponse = core.get(host, path)
}

/** One registered module and what the registry decided for it. */
internal class RegistryEntry(
    val module: Module,
    val manifest: ModuleManifest,
) {
    var state: ModuleState = ModuleState.DISABLED
    var granted: Grant = Grant.NONE
    var pending: ConsentRequest? = null

    /** Starts the module with a fresh context; a throwing start (or factory) leaves it stopped, its stop() called. */
    fun start(
        contexts: ContextFactory,
        http: HttpPort,
    ) {
        state = ModuleState.RUNNING
        val started = runCatching { module.start(contexts.create(snapshot(manifest), http)) }
        if (started.isFailure) {
            state = ModuleState.STOPPED
            halt()
        }
    }

    /** Calls the module's stop() once; a throwing stop() is caught (Module contract). */
    fun halt() {
        runCatching { module.stop() }
    }

    /** A fresh copy per call: a caller that casts and changes its granted sets changes nothing the registry holds. */
    fun status(): ModuleStatus =
        ModuleStatus(snapshot(manifest), state, Grant(granted.permissions.toSet(), granted.hosts.toSet()))
}
