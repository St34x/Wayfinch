// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.HttpPort
import app.hudcompanion.moduleapi.Module
import app.hudcompanion.moduleapi.RevocableHttpPort
import app.hudcompanion.moduleapi.validate

/**
 * The core's module registry (T1.155c: widening gate, revocation stop, live apply). Pure: no
 * I/O, clock or thread; the core calls it, from any thread. Every call holds the registry's lock, also while module
 * start() and stop() run, except [revoked] and the egress cut of [stopAllRevoked].
 * - [register] keeps a copy of the manifest it validated itself and refuses a repeated id or a skill namespace another
 *   module claims.
 * - [enable] turns a module that declares no permission and no host on at once (PQ5). One that declares any returns
 *   [Change.NeedsConsent] every time it is enabled from off (PQ10), and nothing is on until [grantConsent] passes a
 *   token the [consent] port accepts for exactly that request. [restore] turns a module on again at app start with
 *   the set granted before; a manifest that now declares more (a new version) asks for the difference.
 * - [disable] works from every state, also after revocation, and never asks.
 * - [stopAllRevoked] cuts all egress ([RevocableHttpPort.refuseAll]; tried again only after it threw), stops every
 *   running module once and refuses every later start, enable, restore and consent for the life of the registry.
 *   A session end is not one.
 * - Live apply: while a glasses session is up ([onConnected]) a change starts or stops the module at once; without
 *   one it is stored and applied exactly once on the next [onConnected]. The registry never connects or restarts.
 * Modules get the core's HTTP port only as a plain [HttpPort].
 */
public class ModuleRegistry(
    private val http: RevocableHttpPort,
    private val consent: ConsentPort,
    private val contexts: ContextFactory,
) {
    private val entries = LinkedHashMap<String, RegistryEntry>()
    private val moduleHttp: HttpPort = ModuleHttpView(http)
    private var serial = 0L
    private var connected = false

    /** Guards [cutDone] only; never held while module code runs. */
    private val cutLock = Any()
    private var cutDone = false

    /** Guarded by the registry's lock: the revocation stops ran. */
    private var stopsDone = false

    /** True once [stopAllRevoked] was entered; never false again. Read without the registry's lock. */
    @Volatile
    public var revoked: Boolean = false
        private set

    /** A copy of what the registry holds for every module, in registration order. */
    public val statuses: List<ModuleStatus>
        @Synchronized get() = entries.values.map { it.status() }

    /** Adds [module] as [ModuleState.DISABLED]. The manifest is read once and copied before it is validated. */
    @Synchronized
    public fun register(module: Module): Change {
        val manifest = snapshot(module.manifest)
        val errors = validate(manifest)
        val claimed = entries.values.flatMap { it.manifest.skills }.toSet()
        return when {
            errors.isNotEmpty() -> {
                Change.Refused(Refusal.INVALID_MANIFEST, errors)
            }

            manifest.id in entries -> {
                Change.Refused(Refusal.DUPLICATE_ID)
            }

            manifest.skills.any { it in claimed } -> {
                Change.Refused(Refusal.SKILL_CLAIMED)
            }

            else -> {
                entries[manifest.id] = RegistryEntry(module, manifest)
                Change.Applied(ModuleState.DISABLED)
            }
        }
    }

    /** Switches [id] on; asks for consent when it declares any permission or host (every time, PQ10). */
    @Synchronized
    public fun enable(id: String): Change = turnOn(id, Grant.NONE)

    /** Switches [id] on at app start with what was [granted] before; only what the manifest adds needs consent. */
    @Synchronized
    public fun restore(
        id: String,
        granted: Grant,
    ): Change = turnOn(id, Grant(granted.permissions.toSet(), granted.hosts.toSet()))

    /** Applies the pending request of [id] if [consent] accepts [token] for it; a refused token changes nothing. */
    @Synchronized
    public fun grantConsent(
        id: String,
        token: ConsentToken,
    ): Change {
        val entry = entries[id]
        val request = entry?.pending
        val accepted = { r: ConsentRequest -> runCatching { consent.verify(r, token) }.getOrDefault(false) }
        return when {
            entry == null -> Change.Refused(Refusal.UNKNOWN_MODULE)

            revoked -> Change.Refused(Refusal.REVOKED)

            request == null -> Change.Refused(Refusal.NO_PENDING_CONSENT)

            !requiresOn(entry.manifest, entries) -> Change.Refused(Refusal.REQUIRES_MISSING)

            !accepted(request) -> Change.Refused(Refusal.CONSENT_REFUSED)

            // The port may have called back into the registry: apply only the request it accepted, if still open.
            revoked || entry.pending !== request -> Change.Refused(Refusal.NO_PENDING_CONSENT)

            else -> switchOn(entry, declared(entry.manifest))
        }
    }

    /** Switches [id] off from any state: a running module is stopped, the grant and any open request are dropped. */
    @Synchronized
    public fun disable(id: String): Change {
        val entry = entries[id] ?: return Change.Refused(Refusal.UNKNOWN_MODULE)
        val wasRunning = entry.state == ModuleState.RUNNING
        entry.state = ModuleState.DISABLED
        entry.granted = Grant.NONE
        entry.pending = null
        if (wasRunning) entry.halt()
        return Change.Applied(ModuleState.DISABLED)
    }

    /**
     * The core's `Revoked` event: refuses all egress first, then stops every running module once. One-way.
     * refuseAll runs outside the registry's lock, which a blocked module start() or stop() may hold, so egress is cut
     * at once; the stops wait for that lock. A refuseAll that threw is tried again by the next call; the modules are
     * still stopped and the exception is rethrown.
     */
    public fun stopAllRevoked() {
        revoked = true
        val cut =
            synchronized(cutLock) {
                if (cutDone) Result.success(Unit) else runCatching { http.refuseAll() }.also { cutDone = it.isSuccess }
            }
        synchronized(this) {
            if (stopsDone) return@synchronized
            stopsDone = true
            for (entry in entries.values.toList()) {
                val wasRunning = entry.state == ModuleState.RUNNING
                if (entry.state.isOn) entry.state = ModuleState.STOPPED
                if (entry.state == ModuleState.PENDING_CONSENT) entry.state = ModuleState.DISABLED
                entry.pending = null
                if (wasRunning) entry.halt()
            }
        }
        cut.getOrThrow()
    }

    /** A glasses session is up: starts every module that is on and not running, once. */
    @Synchronized
    public fun onConnected() {
        connected = true
        for (entry in entries.values.toList()) {
            val waiting = entry.state == ModuleState.ENABLED || entry.state == ModuleState.STOPPED
            if (waiting && !revoked) entry.start(contexts, moduleHttp)
        }
    }

    /** The glasses session ended: every running module is stopped once and starts again on the next [onConnected]. */
    @Synchronized
    public fun onDisconnected() {
        connected = false
        for (entry in entries.values.toList()) {
            if (entry.state == ModuleState.RUNNING) {
                entry.state = ModuleState.STOPPED
                entry.halt()
            }
        }
    }

    private fun turnOn(
        id: String,
        baseline: Grant,
    ): Change {
        val entry = entries[id]
        val delta = entry?.let { declared(it.manifest) - baseline }
        return when {
            entry == null || delta == null -> {
                Change.Refused(Refusal.UNKNOWN_MODULE)
            }

            revoked -> {
                Change.Refused(Refusal.REVOKED)
            }

            entry.state.isOn -> {
                Change.Applied(entry.state)
            }

            !requiresOn(entry.manifest, entries) -> {
                Change.Refused(Refusal.REQUIRES_MISSING)
            }

            delta.isEmpty -> {
                switchOn(entry, declared(entry.manifest))
            }

            else -> {
                serial += 1
                val request = ConsentRequest(id, entry.manifest.version, delta, serial)
                entry.pending = request
                entry.state = ModuleState.PENDING_CONSENT
                Change.NeedsConsent(request, entry.manifest.requires.toList())
            }
        }
    }

    private fun switchOn(
        entry: RegistryEntry,
        grant: Grant,
    ): Change {
        entry.pending = null
        entry.granted = grant
        entry.state = ModuleState.ENABLED
        if (connected) entry.start(contexts, moduleHttp)
        return Change.Applied(entry.state)
    }
}
