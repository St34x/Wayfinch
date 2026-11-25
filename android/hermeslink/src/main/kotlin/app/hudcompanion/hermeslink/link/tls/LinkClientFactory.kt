// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import app.hudcompanion.hermeslink.identity.TrustLoad
import okhttp3.CertificatePinner
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import java.security.KeyStore
import java.time.Duration
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/** TLS 1.3 only (SAT-PL-52, Q3); OkHttp's modern cipher list, no cleartext fallback. */
public val LINK_CONNECTION_SPEC: ConnectionSpec =
    ConnectionSpec
        .Builder(ConnectionSpec.MODERN_TLS)
        .tlsVersions(TlsVersion.TLS_1_3)
        .build()

/**
 * Builds the link's [OkHttpClient]: device key manager (SAT-PL-50), the stored pins for the stored host
 * (SAT-PL-51, root pins accepted), TLS 1.3 only (SAT-PL-52), no redirects (SAT-PL-53), a WebSocket ping every 25 s
 * (the protocol's `ping` period; OkHttp fails a socket whose pong is missing). The host is checked inside the
 * handshake ([HostCheckingSocketFactory]), so a server with a certificate for another host never gets the device
 * certificate; the pins are checked after the handshake. [trustManager] defaults to the platform roots and must be an
 * [X509ExtendedTrustManager]: Conscrypt checks the host inside the handshake only for an extended one (SunJSSE wraps
 * a plain one), so a plain one throws [IllegalArgumentException] here. Each factory builds one base client from a fresh
 * `OkHttpClient.Builder()` with OkHttp's defaults (no interceptor, event listener, cache, cookie or authenticator);
 * only [dns] and [socketFactory] are taken from the caller (test hooks; T1.24b, row O04). Every [build] returns
 * `base.newBuilder()` with the plan's TLS parts, so all plans share the base's `Dispatcher` and `ConnectionPool`
 * (security G4); a pooled connection is not reused across plans, because its `Address` holds the socket factory and
 * the pinner. A replaced client is never shut down: that could stop a connection that is still closing.
 */
public class LinkClientFactory(
    private val trustManager: X509TrustManager = platformTrustManager(),
    dns: Dns = Dns.SYSTEM,
    socketFactory: SocketFactory = SocketFactory.getDefault(),
) {
    init {
        require(trustManager is X509ExtendedTrustManager) { "the link trust manager must be extended" }
    }

    private val base: OkHttpClient =
        OkHttpClient
            .Builder()
            .dns(dns)
            .socketFactory(socketFactory)
            .connectionSpecs(listOf(LINK_CONNECTION_SPEC))
            .followRedirects(false)
            .followSslRedirects(false)
            .pingInterval(Duration.ofSeconds(PING_SECONDS))
            .build()

    /**
     * The client for [trust]; its pinner holds every stored pin and only those, for the stored host only. Throws
     * [IllegalArgumentException] for a pin OkHttp cannot read (bad base64); the planner turns that into a refusal.
     */
    public fun build(
        trust: TrustLoad.Trusted,
        keyManager: DeviceKeyManager,
    ): OkHttpClient {
        val host = trust.origin.toHttpUrl().host
        val pins = CertificatePinner.Builder()
        trust.pins.forEach { pins.add(host, it) }
        val pinner = pins.build()
        val context = SSLContext.getInstance("TLS")
        context.init(arrayOf(keyManager), arrayOf(trustManager), null)
        return base
            .newBuilder()
            .sslSocketFactory(HostCheckingSocketFactory(context.socketFactory), trustManager)
            .certificatePinner(pinner)
            .build()
    }

    private companion object {
        const val PING_SECONDS = 25L
    }
}

/**
 * The client of the speech provider's socket ([app.hudcompanion.hermeslink.link.SpeechSockets], T1.452): OkHttp's
 * defaults (platform roots, no pins, no device certificate: the provider is not our server). Built here so this file
 * stays the link's one client builder (`LinkCarryTest`); the provider host is checked by `SpeechSockets` (B-51). No
 * redirects: the host check reads only the first URL, so a 3xx on the upgrade ends the stream instead of taking the
 * start message (with the key) and the audio to the host it names.
 */
public fun speechClient(): OkHttpClient =
    OkHttpClient
        .Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

/**
 * [client] with OkHttp's own WebSocket ping every [pingMs] ms (SPEECH-RESILIENCE, setting `voice.stt_ping_ms`: a ping
 * with no pong fails the socket); [pingMs] 0 or less returns [client] itself. Derived from [client], so it keeps its
 * no-redirect rule and shares its `Dispatcher` and `ConnectionPool`; built here because this file is the link's one
 * client builder (`LinkCarryTest`).
 */
public fun speechClient(
    pingMs: Long,
    client: OkHttpClient,
): OkHttpClient = if (pingMs > 0) client.newBuilder().pingInterval(Duration.ofMillis(pingMs)).build() else client

/** The platform's default X509 trust manager (system roots). */
public fun platformTrustManager(): X509TrustManager {
    val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    factory.init(null as KeyStore?)
    return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
}
