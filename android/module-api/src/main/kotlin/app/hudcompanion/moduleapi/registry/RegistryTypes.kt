// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.HttpPort
import app.hudcompanion.moduleapi.ManifestError
import app.hudcompanion.moduleapi.ModuleContext
import app.hudcompanion.moduleapi.ModuleManifest

/**
 * Where a registered module is (T1.155): `disabled → pending_consent → enabled → running ⇄ stopped`.
 * [ENABLED] is on but not started yet (no glasses session); [STOPPED] is on, started before and stopped by a session
 * end or by the revocation stop.
 */
public enum class ModuleState { DISABLED, PENDING_CONSENT, ENABLED, RUNNING, STOPPED }

/** On: the module's grant counts and it runs while a session is up. */
public val ModuleState.isOn: Boolean
    get() = this == ModuleState.ENABLED || this == ModuleState.RUNNING || this == ModuleState.STOPPED

/** Why the registry refused a call. A refused call changed nothing. */
public enum class Refusal {
    INVALID_MANIFEST,
    DUPLICATE_ID,
    SKILL_CLAIMED,
    UNKNOWN_MODULE,
    REVOKED,
    REQUIRES_MISSING,
    NO_PENDING_CONSENT,
    CONSENT_REFUSED,
}

/** The Android permissions and network hosts a consent covers (gaining either one is widening). */
public data class Grant(
    public val permissions: Set<String>,
    public val hosts: Set<String>,
) {
    public val isEmpty: Boolean get() = permissions.isEmpty() && hosts.isEmpty()

    public companion object {
        public val NONE: Grant = Grant(emptySet(), emptySet())
    }
}

/**
 * One request for consent: what module [id] at [version] gains ([delta]). [serial] is new for every request within one
 * registry (it starts at 1 again in a new registry, e.g. after an app restart), so within that registry a consent given
 * for one request cannot be replayed for another, nor for the same module enabled again later. v1 asks for no consent
 * (no v1 module declares a host or permission); the production port must bind more than [serial] (T2.19).
 */
public data class ConsentRequest(
    public val id: String,
    public val version: String,
    public val delta: Grant,
    public val serial: Long,
)

/** The opaque proof of a consent (in the app: the consent key signature over the request), read by a [ConsentPort]. */
public interface ConsentToken

/** Checks [token] against the exact [request] it must have been given for; any doubt is a refusal. */
public fun interface ConsentPort {
    public fun verify(
        request: ConsentRequest,
        token: ConsentToken,
    ): Boolean
}

/** Builds the context of one module start. [http] is the only HTTP port the module may get: never the core's own. */
public fun interface ContextFactory {
    public fun create(
        manifest: ModuleManifest,
        http: HttpPort,
    ): ModuleContext
}

/** The answer of a registry call. */
public sealed interface Change {
    /** The call took effect; the module is now in [state]. */
    public data class Applied(
        public val state: ModuleState,
    ) : Change

    /** Nothing is on yet: the phone shows [delta] (and [requires]) and passes the consent to `grantConsent`. */
    public data class NeedsConsent(
        public val request: ConsentRequest,
        public val requires: List<String>,
    ) : Change {
        public val delta: Grant get() = request.delta
    }

    /** Nothing changed. [errors] lists the broken manifest rules for [Refusal.INVALID_MANIFEST]. */
    public data class Refused(
        public val refusal: Refusal,
        public val errors: List<ManifestError> = emptyList(),
    ) : Change
}

/** What the registry holds for one module: a copy of the manifest it validated, the state and the granted set. */
public data class ModuleStatus(
    public val manifest: ModuleManifest,
    public val state: ModuleState,
    public val granted: Grant,
)
