// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.tls.DeviceTlsFixture.Companion.HOST
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * T1.24h item 10 (the T1.24a carry, row O04, with F-1): the link's TLS on Android's own stack (Conscrypt), with a
 * device identity from the real `DeviceKeys` in the emulator's `AndroidKeyStore` and the platform trust manager's
 * class. (i) Conscrypt passes the server's `issuers` and `"EC"` to `chooseClientAlias`, which picks the device alias;
 * (ii) both F-1 variants (`newCall`, `newWebSocket`): a server whose certificate names another host never sees the
 * device certificate, the server for the stored host does.
 */
@RunWith(AndroidJUnit4::class)
class LinkTlsInstrumentedTest {
    private val fx = DeviceTlsFixture()
    private val idLines = CopyOnWriteArrayList<String>()
    private val device = KeystoreTestIdentity.install(fx.deviceCa, IdentityLog { idLines += it })
    private val trust = DeviceTlsFixture.productionTrust(fx.serverRoot)

    @After
    fun cleanUp() {
        fx.server.shutdown()
        KeystoreTestIdentity.deleteAll()
    }

    private fun planFor(raw: RawTlsServer): LinkPlan.Connect {
        val stored = TrustLoad.Trusted("https://$HOST:${raw.port}", listOf(fx.rootPin()))
        val inputs = LinkInputs(stored, TokenLoad.Present(fx.token), device.identity)
        return fx.planner(trustManager = trust).plan(inputs) as LinkPlan.Connect
    }

    private fun seenByCall(leafHost: String): List<Certificate> =
        RawTlsServer(fx.serverCerts(leafHost)).use { raw ->
            val connect = planFor(raw)
            runCatching {
                connect.client
                    .newCall(connect.request)
                    .execute()
                    .close()
            }
            raw.clientCerts()
        }

    private fun seenByWebSocket(leafHost: String): List<Certificate> =
        RawTlsServer(fx.serverCerts(leafHost)).use { raw ->
            val connect = planFor(raw)
            val socket = connect.client.newWebSocket(connect.request, object : WebSocketListener() {})
            try {
                raw.clientCerts()
            } finally {
                socket.cancel()
            }
        }

    @Test
    fun conscryptGivesChooseClientAliasTheIssuersAndEcAndItPicksTheDeviceKeysAlias() {
        val recorder = RecordingKeyManager(device.keyManager)
        val context = SSLContext.getInstance("TLS").apply { init(arrayOf(recorder), arrayOf(trust), null) }
        assertEquals("Android's TLS provider (Conscrypt)", "AndroidOpenSSL", context.provider.name)
        val seen =
            RawTlsServer(fx.serverCerts(HOST)).use { raw ->
                (context.socketFactory.createSocket(HOST, raw.port) as SSLSocket).use { socket ->
                    socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    socket.startHandshake()
                }
                raw.clientCerts()
            }
        assertTrue("Conscrypt never asked the key manager for a client alias", recorder.asks.isNotEmpty())
        val ask = recorder.asks.first()
        assertTrue("key types ${ask.keyTypes}", "EC" in ask.keyTypes)
        val deviceCa = fx.deviceCa.certificate.subjectX500Principal
        assertTrue("issuers ${ask.issuers} lack the device CA", deviceCa in ask.issuers)
        assertEquals(device.alias, ask.chosen)
        assertEquals(listOf<Certificate>(device.leaf), seen)
    }

    @Test
    fun theProductionTrustManagerIsExtended() {
        val platform = platformTrustManager()
        assertTrue("platformTrustManager() ${platform.javaClass.name}", platform is X509ExtendedTrustManager)
        assertTrue("the test anchors' trust manager", trust is X509ExtendedTrustManager)
        assertEquals("same class as the production one", platform.javaClass, trust.javaClass)
    }

    @Test
    fun f1NewCallAServerForAnotherHostNeverSeesTheDeviceCertificate() {
        assertEquals(emptyList<Certificate>(), seenByCall("wrong.invalid"))
    }

    @Test
    fun f1NewCallControlTheServerForTheStoredHostSeesTheDeviceKeysCertificate() {
        assertEquals(listOf<Certificate>(device.leaf), seenByCall(HOST))
    }

    @Test
    fun f1NewWebSocketAServerForAnotherHostNeverSeesTheDeviceCertificate() {
        assertEquals(emptyList<Certificate>(), seenByWebSocket("wrong.invalid"))
    }

    @Test
    fun f1NewWebSocketControlTheServerForTheStoredHostSeesTheDeviceKeysCertificate() {
        assertEquals(listOf<Certificate>(device.leaf), seenByWebSocket(HOST))
    }

    /**
     * SAT-PL-55 with the real `DeviceKeys` (T1.23e line, REV N-5 of T1.24h): the device certificate's `notAfter` gives
     * the re-enrol plan with no attempt, `activeAlias()` still names the same alias, and no `DeviceKeys` write was made
     * (every identity alias and chain unchanged, no install or retire line).
     */
    @Test
    fun sat55AtNotAfterOfTheDeviceKeysIdentityTheAliasIsKeptAndNothingIsWritten() {
        fx.serve()
        fx.server.enqueue(MockResponse())
        val before = KeystoreTestIdentity.entries()
        val linesBefore = idLines.size
        val stored = TrustLoad.Trusted(fx.origin(), listOf(fx.rootPin()))
        val inputs = LinkInputs(stored, TokenLoad.Present(fx.token), device.identity)
        val atNotAfter = fx.planner(now = device.leaf.notAfter.toInstant(), trustManager = trust)
        assertEquals(LinkPlan.Reenrol, fx.assertNoAttempt(atNotAfter.plan(inputs)))
        assertEquals(device.alias, device.keys.activeAlias())
        assertEquals("identity aliases and chains", before, KeystoreTestIdentity.entries())
        val written = idLines.drop(linesBefore).filter { "install" in it || "retire" in it }
        assertEquals("DeviceKeys writes", emptyList<String>(), written)
    }
}

/** One `choose*ClientAlias` call as the TLS stack made it. */
data class AliasAsk(
    val keyTypes: List<String>,
    val issuers: List<Principal>,
    val chosen: String?,
)

/** Records what the TLS stack passes to the client-alias choice of [inner] and what [inner] answered. */
class RecordingKeyManager(
    private val inner: X509ExtendedKeyManager,
) : X509ExtendedKeyManager() {
    val asks = CopyOnWriteArrayList<AliasAsk>()

    private fun record(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        chosen: String?,
    ): String? {
        asks += AliasAsk(keyType?.toList().orEmpty(), issuers?.toList().orEmpty(), chosen)
        return chosen
    }

    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? = record(keyType, issuers, inner.chooseClientAlias(keyType, issuers, socket))

    override fun chooseEngineClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?,
    ): String? = record(keyType, issuers, inner.chooseEngineClientAlias(keyType, issuers, engine))

    override fun getClientAliases(
        keyType: String?,
        issuers: Array<out Principal>?,
    ): Array<String>? = inner.getClientAliases(keyType, issuers)

    override fun getServerAliases(
        keyType: String?,
        issuers: Array<out Principal>?,
    ): Array<String>? = inner.getServerAliases(keyType, issuers)

    override fun chooseServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? = inner.chooseServerAlias(keyType, issuers, socket)

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? = inner.getCertificateChain(alias)

    override fun getPrivateKey(alias: String?): PrivateKey? = inner.getPrivateKey(alias)
}
