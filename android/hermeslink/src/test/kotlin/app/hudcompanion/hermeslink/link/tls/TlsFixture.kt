// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import okhttp3.CertificatePinner
import okhttp3.Dns
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.Assertions.assertEquals
import java.net.InetAddress
import java.net.Socket
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Certificates and a MockWebServer for the T1.24a tests: a device CA, a pinned server root and an unrelated root. */
class TlsFixture {
    val start: Instant = Instant.now().minus(Duration.ofHours(1))
    val server = MockWebServer()
    val deviceCa: HeldCertificate = ca("device-ca")
    val otherDeviceCa: HeldCertificate = ca("other-device-ca")
    val deviceLeaf: HeldCertificate =
        HeldCertificate
            .Builder()
            .commonName("device")
            .signedBy(deviceCa)
            .validityInterval(start.toEpochMilli(), start.plus(Duration.ofDays(1)).toEpochMilli())
            .build()
    val serverRoot: HeldCertificate = ca("server-root", 1)
    val serverIntermediate: HeldCertificate = ca("server-intermediate", 0, serverRoot)
    val unrelatedRoot: HeldCertificate = ca("unrelated-root", 1)
    val dnsCalls = AtomicInteger()
    val socketCalls = AtomicInteger()
    val countingDns: Dns =
        object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                dnsCalls.incrementAndGet()
                return Dns.SYSTEM.lookup(hostname)
            }
        }
    val countingSockets: SocketFactory = CountingSocketFactory(socketCalls)

    /** The client trusts both server roots, so only the pinner tells them apart. */
    val clientTrust: HandshakeCertificates =
        HandshakeCertificates
            .Builder()
            .addTrustedCertificate(serverRoot.certificate)
            .addTrustedCertificate(unrelatedRoot.certificate)
            .build()

    val token = Token("planted-link-token-7d1e")

    /** The device certificate's `notAfter` (SAT-PL-55's fake clock). */
    val notAfter: Instant get() = deviceLeaf.certificate.notAfter.toInstant()

    fun keyManager(): DeviceKeyManager =
        DeviceKeyManager("wf-identity-test", listOf(deviceLeaf.certificate), deviceLeaf.keyPair.private)

    fun identity(): LinkIdentity = LinkIdentity(keyManager())

    fun rootPin(): String = CertificatePinner.pin(serverRoot.certificate)

    fun origin(server: MockWebServer): String = "https://${server.hostName}:${server.port}"

    /** The next recorded request; fails after 5 s instead of blocking a planted-negative run forever. */
    fun taken(): RecordedRequest = checkNotNull(server.takeRequest(TAKE_SECONDS, TimeUnit.SECONDS)) { "no request" }

    fun inputs(
        server: MockWebServer,
        pins: List<String> = listOf(rootPin()),
    ): LinkInputs = LinkInputs(TrustLoad.Trusted(origin(server), pins), TokenLoad.Present(token), identity())

    fun planner(now: Instant = Instant.now()): LinkPlanner =
        LinkPlanner(LinkClientFactory(clientTrust.trustManager, countingDns, countingSockets)) { now }

    /**
     * SAT-PL-26/55: runs [plan] first if it is a [LinkPlan.Connect] (a failed attempt still counts), then asserts that
     * no DNS lookup, socket or request happened; returns [plan] for the caller's reason check.
     */
    fun assertNoAttempt(plan: LinkPlan): LinkPlan {
        if (plan is LinkPlan.Connect) {
            runCatching {
                plan.client
                    .newCall(plan.request)
                    .execute()
                    .close()
            }
        }
        assertEquals(0, dnsCalls.get(), "DNS lookups")
        assertEquals(0, socketCalls.get(), "sockets")
        assertEquals(0, server.requestCount, "requests")
        return plan
    }

    /** Server certificates: a leaf for [host] under [signer]; client certificates from [clientCa] are asked for. */
    fun serverCerts(
        host: String,
        signer: HeldCertificate = serverIntermediate,
        clientCa: HeldCertificate = deviceCa,
    ): HandshakeCertificates {
        val leaf =
            HeldCertificate
                .Builder()
                .commonName("server")
                .addSubjectAlternativeName(host)
                .signedBy(signer)
                .build()
        return HandshakeCertificates
            .Builder()
            .heldCertificate(leaf, signer.certificate)
            .addTrustedCertificate(clientCa.certificate)
            .build()
    }

    /** Starts [server] with a leaf for [san] under [signer]; asks for (not requires) a cert from [clientCa]. */
    fun serve(
        san: String? = null,
        signer: HeldCertificate = serverIntermediate,
        clientCa: HeldCertificate = deviceCa,
        protocols: Array<String>? = null,
    ) {
        server.start(InetAddress.getByName("localhost"), 0)
        val factory = serverCerts(san ?: server.hostName, signer, clientCa).sslSocketFactory()
        server.useHttps(protocols?.let { ProtocolsFactory(factory, it) } ?: factory, false)
        server.requestClientAuth()
    }

    private fun ca(
        name: String,
        depth: Int = 0,
        signer: HeldCertificate? = null,
    ): HeldCertificate {
        val builder = HeldCertificate.Builder().commonName(name).certificateAuthority(depth)
        signer?.let { builder.signedBy(it) }
        return builder.build()
    }
}

/** A server socket factory that enables only [protocols] (the TLS 1.2-only server of SAT-PL-52). */
class ProtocolsFactory(
    private val delegate: SSLSocketFactory,
    private val protocols: Array<String>,
) : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(
        s: Socket?,
        host: String?,
        port: Int,
        autoClose: Boolean,
    ): Socket = only(delegate.createSocket(s, host, port, autoClose))

    override fun createSocket(
        host: String?,
        port: Int,
    ): Socket = only(delegate.createSocket(host, port))

    override fun createSocket(
        host: String?,
        port: Int,
        localHost: InetAddress?,
        localPort: Int,
    ): Socket = only(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(
        host: InetAddress?,
        port: Int,
    ): Socket = only(delegate.createSocket(host, port))

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket = only(delegate.createSocket(address, port, localAddress, localPort))

    private fun only(socket: Socket): Socket {
        (socket as SSLSocket).enabledProtocols = protocols
        return socket
    }
}

private const val TAKE_SECONDS = 5L
