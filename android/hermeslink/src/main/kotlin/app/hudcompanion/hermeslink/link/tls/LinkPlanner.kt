// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import okhttp3.Request
import java.security.cert.X509Certificate
import java.time.Instant

/** Why the link makes no connection attempt. Each one leads to the link's error state; nothing is wiped. */
public enum class RefuseReason {
    TRUST_MISSING,
    TRUST_UNREADABLE,
    TOKEN_MISSING,
    TOKEN_UNREADABLE,
    NO_IDENTITY,
    BAD_ORIGIN,
}

/** The decision taken before any DNS lookup or socket: connect with [Connect], re-enrol, or refuse. */
public sealed interface LinkPlan {
    /** Connect: [request] goes to `wss://<stored host>[:port]/ws` with exactly one `Authorization` header. */
    public class Connect private constructor(
        @get:JvmSynthetic internal val client: okhttp3.OkHttpClient,
        @get:JvmSynthetic internal val request: Request,
    ) : LinkPlan {
        /** Module-only: `:app` cannot build a plan with another client or read the request's token (security G1). */
        internal companion object {
            @JvmSynthetic
            operator fun invoke(
                client: okhttp3.OkHttpClient,
                request: Request,
            ): Connect = Connect(client, request)
        }
    }

    /** The device certificate's `notAfter` is reached (PQ12): no attempt, re-enrol, nothing wiped. */
    public data object Reenrol : LinkPlan

    public data class Refused(
        public val reason: RefuseReason,
    ) : LinkPlan
}

/** The installed device identity; [leaf] (for `notAfter`) is the certificate its key manager sends. */
public class LinkIdentity(
    public val keyManager: DeviceKeyManager,
) {
    public val leaf: X509Certificate get() = keyManager.leaf
}

/** What the stores returned; [identity] is null when `DeviceKeys` has no installed alias. */
public class LinkInputs(
    public val trust: TrustLoad,
    public val token: TokenLoad,
    public val identity: LinkIdentity?,
)

/** Turns the stored state into a [LinkPlan]; the only place the link client is built (T1.24a). */
public class LinkPlanner(
    private val clients: LinkClientFactory,
    private val now: () -> Instant,
) {
    /**
     * Decides without touching the network; a [LinkPlan.Connect] is the only plan that can open a socket. A stored
     * value that OkHttp refuses gives a [LinkPlan.Refused], never an exception.
     */
    public fun plan(inputs: LinkInputs): LinkPlan {
        val trust = inputs.trust
        val token = inputs.token
        val identity = inputs.identity
        return when {
            trust is TrustLoad.Missing -> LinkPlan.Refused(RefuseReason.TRUST_MISSING)
            trust !is TrustLoad.Trusted -> LinkPlan.Refused(RefuseReason.TRUST_UNREADABLE)
            token is TokenLoad.Missing -> LinkPlan.Refused(RefuseReason.TOKEN_MISSING)
            token !is TokenLoad.Present -> LinkPlan.Refused(RefuseReason.TOKEN_UNREADABLE)
            identity == null -> LinkPlan.Refused(RefuseReason.NO_IDENTITY)
            !now().isBefore(identity.leaf.notAfter.toInstant()) -> LinkPlan.Reenrol
            else -> connect(trust, token, identity)
        }
    }

    private fun connect(
        trust: TrustLoad.Trusted,
        token: TokenLoad.Present,
        identity: LinkIdentity,
    ): LinkPlan {
        val url = LinkUrl.derive(trust.origin) ?: return LinkPlan.Refused(RefuseReason.BAD_ORIGIN)
        return connectTo(url, trust, token, identity)
    }

    /**
     * The URL and the header are separate steps, so each refusal names its own input: a URL OkHttp refuses is
     * [RefuseReason.BAD_ORIGIN], a token it refuses in a header [RefuseReason.TOKEN_UNREADABLE]. The URL and client
     * refusals are defence in depth behind [LinkUrl.derive] and [TrustLoad.Trusted]. Private: [url] is always
     * [LinkUrl.derive] of the stored origin, so no caller can aim the token at another host (security F6 (d)).
     */
    private fun connectTo(
        url: String,
        trust: TrustLoad.Trusted,
        token: TokenLoad.Present,
        identity: LinkIdentity,
    ): LinkPlan {
        val target = unlessRefused { Request.Builder().url(url) } ?: return LinkPlan.Refused(RefuseReason.BAD_ORIGIN)
        val request = unlessRefused { target.header(AUTHORIZATION, "Bearer ${token.token.value}").build() }
        val client = request?.let { unlessRefused { clients.build(trust, identity.keyManager) } }
        return when {
            request == null -> LinkPlan.Refused(RefuseReason.TOKEN_UNREADABLE)
            client == null -> LinkPlan.Refused(RefuseReason.TRUST_UNREADABLE)
            else -> LinkPlan.Connect(client, request)
        }
    }

    private companion object {
        const val AUTHORIZATION = "Authorization"
    }
}

/** [block]'s value, or null when OkHttp refuses a stored value with [IllegalArgumentException] (security F-2). */
private inline fun <T : Any> unlessRefused(block: () -> T): T? =
    try {
        block()
    } catch (ignored: IllegalArgumentException) {
        null
    }
