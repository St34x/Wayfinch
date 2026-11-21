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
import org.junit.Assert.assertEquals
import java.net.InetAddress
import java.security.KeyStore
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * The emulator copy of the unit tests' `TlsFixture` (T1.24h item 10; `src/test` is not on the instrumented classpath):
 * a device CA, a pinned server root and an unrelated root, a MockWebServer on `localhost` (the literal host: the
 * emulator's reverse lookup is not relied on), counting `Dns` and `SocketFactory`. Throwaway keys made at test time.
 */
class DeviceTlsFixture {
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

    val token = Token("planted-link-token-i10")

    /** The device certificate's `notAfter` (SAT-PL-55's fake clock). */
    val notAfter: Instant get() = deviceLeaf.certificate.notAfter.toInstant()

    fun keyManager(): DeviceKeyManager =
        DeviceKeyManager("wf-identity-test", listOf(deviceLeaf.certificate), deviceLeaf.keyPair.private)

    fun identity(): LinkIdentity = LinkIdentity(keyManager())

    fun rootPin(): String = CertificatePinner.pin(serverRoot.certificate)

    fun origin(): String = "https://$HOST:${server.port}"

    /** The next recorded request; fails after 5 s instead of blocking a planted-negative run forever. */
    fun taken(): RecordedRequest = checkNotNull(server.takeRequest(TAKE_SECONDS, TimeUnit.SECONDS)) { "no request" }

    fun inputs(
        pins: List<String> = listOf(rootPin()),
        identity: LinkIdentity = identity(),
    ): LinkInputs = LinkInputs(TrustLoad.Trusted(origin(), pins), TokenLoad.Present(token), identity)

    fun planner(
        now: Instant = Instant.now(),
        trustManager: X509TrustManager = clientTrust.trustManager,
    ): LinkPlanner = LinkPlanner(LinkClientFactory(trustManager, countingDns, countingSockets)) { now }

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
        assertEquals("DNS lookups", 0, dnsCalls.get())
        assertEquals("sockets", 0, socketCalls.get())
        assertEquals("requests", 0, server.requestCount)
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
        san: String = HOST,
        signer: HeldCertificate = serverIntermediate,
        clientCa: HeldCertificate = deviceCa,
        protocols: Array<String>? = null,
    ) {
        server.start(InetAddress.getByName(HOST), 0)
        val factory = serverCerts(san, signer, clientCa).sslSocketFactory()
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

    companion object {
        const val HOST = "localhost"
        private const val TAKE_SECONDS = 5L

        /**
         * The platform's trust manager with [roots] as its only anchors: the same factory and class as
         * `platformTrustManager()` (the default algorithm), initialised with a test key store instead of the system
         * roots, which a test server cannot chain to. This is what `HandshakeCertificates` builds on Android too.
         */
        fun productionTrust(vararg roots: HeldCertificate): X509TrustManager {
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
            roots.forEachIndexed { i, root -> store.setCertificateEntry("root-$i", root.certificate) }
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(store)
            return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
        }
    }
}
