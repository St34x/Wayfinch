// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import app.hudcompanion.protocol.revoke.RevocationMarker
import okhttp3.Response
import java.io.InputStream
import java.net.UnknownHostException
import java.security.cert.CertPathBuilderException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.time.Duration
import javax.net.ssl.SSLPeerUnverifiedException

/** Builds [LinkEvent]s from what OkHttp reports; the `403` body goes only to [RevocationMarker]. */
public object LinkEvents {
    /** The `Retry-After` clamp in seconds: every [LinkEvent.Refused.retryAfter] lies in 1..3600 s. */
    private const val MIN_RETRY_AFTER = 1L
    private const val MAX_RETRY_AFTER = 3600L

    /** At most this many links of a cause chain are read: a cyclic chain ends the walk too. */
    private const val MAX_CAUSES = 16

    /** A refused upgrade; [body] is read (at most 1 025 bytes) only for a `403` with the JSON media type. */
    public fun upgrade(
        status: Int,
        contentType: String?,
        retryAfter: String?,
        body: InputStream,
    ): LinkEvent.Refused =
        LinkEvent.Refused(status, RevocationMarker.classifyUpgrade(status, contentType, body), retryAfterOf(retryAfter))

    /**
     * The event for `WebSocketListener.onFailure`: no [response] is [LinkEvent.Lost]. Call it inside `onFailure`
     * (OkHttp closes the response after it returns); it does not close the response itself.
     */
    public fun failure(response: Response?): LinkEvent {
        if (response == null) return LinkEvent.Lost
        val body = response.body?.byteStream() ?: InputStream.nullInputStream()
        return upgrade(response.code, response.header("Content-Type"), response.header("Retry-After"), body)
    }

    /**
     * The event for `onFailure` with its cause [t] (T1.393, ARC-2): a [response] is the refused upgrade as above; with
     * none, an unknown host is [LinkHop.DNS] and a server certificate or pin the stored trust does not cover is
     * [LinkHop.UNVERIFIED] ([LinkEvent.Unreached]); everything else is [LinkEvent.Lost]. Only the exception types of
     * the cause chain are read, never a message.
     */
    public fun failure(
        t: Throwable,
        response: Response?,
    ): LinkEvent {
        if (response != null) return failure(response)
        return when (val hop = hopOf(t)) {
            LinkHop.UNREACHABLE -> LinkEvent.Lost
            else -> LinkEvent.Unreached(hop)
        }
    }

    /** The hop [t]'s cause chain names: [LinkHop.DNS], [LinkHop.UNVERIFIED] or else [LinkHop.UNREACHABLE]. */
    internal fun hopOf(t: Throwable): LinkHop {
        val chain = generateSequence(t) { it.cause?.takeIf { cause -> cause !== it } }.take(MAX_CAUSES).toList()
        return when {
            chain.any { it is UnknownHostException } -> LinkHop.DNS
            chain.any { it.untrusted() } -> LinkHop.UNVERIFIED
            else -> LinkHop.UNREACHABLE
        }
    }

    /** A pin or hostname mismatch (OkHttp), or a certificate path the trust manager refused. */
    private fun Throwable.untrusted(): Boolean =
        this is SSLPeerUnverifiedException ||
            this is CertificateException ||
            this is CertPathValidatorException ||
            this is CertPathBuilderException

    /** `Retry-After` in whole seconds (digits only, an HTTP date is ignored), clamped to 1..3600 s; else null. */
    private fun retryAfterOf(value: String?): Duration? {
        val text = value?.trim(' ', '\t')
        if (text.isNullOrEmpty() || text.any { it !in '0'..'9' }) return null
        val seconds = (text.toLongOrNull() ?: MAX_RETRY_AFTER).coerceIn(MIN_RETRY_AFTER, MAX_RETRY_AFTER)
        return Duration.ofSeconds(seconds)
    }
}
