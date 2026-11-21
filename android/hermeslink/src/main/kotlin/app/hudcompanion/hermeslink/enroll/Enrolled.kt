// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.DeviceKeys
import app.hudcompanion.hermeslink.identity.ServerTrustStore
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.protocol.enroll.EnrolmentPayload

/**
 * "Enrolled or not" (T1.371 [operator 2026-11-04]; it replaces the T1.23m rule "anything stored or unreadable counts
 * as enrolled"): the phone is enrolled only when its stored identity could connect: the revoked flag is not set,
 * [DeviceKeys.activeAlias] is non-null, the token is `Present` and the trust record is `Trusted`. Anything else (a
 * revoked phone, a lone alias, a lone token or trust record, an `Unreadable` store, a read that throws) is not
 * enrolled, so the start screen opens the enrolment screen: re-enrolment is the way out, never a dead end. The one
 * rule; the screens have none of their own.
 */
public fun isEnrolled(
    keys: DeviceKeys,
    tokens: TokenStore,
    trust: ServerTrustStore,
    revoked: () -> Boolean,
): Boolean = isEnrolled(keys::activeAlias, tokens::load, trust::load, revoked)

/** The rule over the four reads (the JVM rows feed it directly). */
internal fun isEnrolled(
    alias: () -> String?,
    token: () -> TokenLoad,
    trust: () -> TrustLoad,
    revoked: () -> Boolean,
): Boolean =
    holds { !revoked() } &&
        holds { alias() != null } &&
        holds { token() is TokenLoad.Present } &&
        holds { trust() is TrustLoad.Trusted }

/** A read that throws holds nothing: the phone then shows the enrolment screen (recovery over a dead end). */
private inline fun holds(read: () -> Boolean): Boolean = runCatching(read).getOrDefault(false)

/**
 * T1.376a, B3 (SEC-SPEC-05): an enrolment [payload] names another server than the [stored] trust record when its
 * origin (host and port) OR its pin set differs; never by the host alone (same host with other pins is an attacker's
 * key for the real name). A record that is not `Trusted` (missing, unreadable, a read that threw) counts as other.
 */
internal fun isOtherServer(
    stored: TrustLoad?,
    payload: EnrolmentPayload.Parsed,
): Boolean =
    stored !is TrustLoad.Trusted || stored.origin != payload.origin || stored.pins.toSet() != payload.pins.toSet()
