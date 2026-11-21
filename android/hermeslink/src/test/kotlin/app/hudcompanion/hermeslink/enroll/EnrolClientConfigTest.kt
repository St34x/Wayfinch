// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.LINK_CONNECTION_SPEC
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** The enrol client settings (SAT-PL-45 one shot and wait; SAT-PL-47 no `Cache`, no cookie jar) and `prepare`. */
class EnrolClientConfigTest {
    private val lines = mutableListOf<String>()
    private val log = EnrolAnswerLog { lines += it }
    private val payload =
        EnrolmentPayload.Parsed(
            origin = "https://glasses.example.com:8443",
            host = "glasses.example.com",
            code = "AAAAAAAAAAAAAAAAAAAAAA",
            pins = listOf("sha256/" + "A".repeat(43) + "="),
        )

    private fun key(algorithm: String): EnrolmentKey {
        val pair =
            KeyPairGenerator
                .getInstance(algorithm)
                .apply { initialize(if (algorithm == "EC") EC_BITS else RSA_BITS) }
                .generateKeyPair()
        return EnrolmentKey("hermeslink-id-test", KeyLevel.SOFTWARE, pair)
    }

    @Test
    fun `SAT-PL-45 - no retry on a connection failure, no redirects, read and call wait at least 360 s`() {
        val client = EnrolClient(log).client(payload)
        assertFalse(client.retryOnConnectionFailure, "retryOnConnectionFailure")
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertTrue(client.readTimeoutMillis >= WAIT_MS, "read timeout ${client.readTimeoutMillis}")
        assertTrue(client.callTimeoutMillis >= WAIT_MS, "call timeout ${client.callTimeoutMillis}")
    }

    @Test
    fun `SAT-PL-45 - the body is one-shot application-json and hides itself from toString`() {
        val body = OneShotJsonBody("""{"code":"secret"}""")
        assertTrue(body.isOneShot())
        assertEquals("application/json", body.contentType().toString())
        val sink = Buffer()
        body.writeTo(sink)
        assertEquals(body.contentLength(), sink.size)
        assertFalse("secret" in body.toString())
    }

    @Test
    fun `SAT-PL-47 - the enrol client has no Cache and no cookie jar`() {
        val client = EnrolClient(log).client(payload)
        assertNull(client.cache, "cache")
        assertSame(CookieJar.NO_COOKIES, client.cookieJar)
        assertTrue(client.interceptors.isEmpty() && client.networkInterceptors.isEmpty())
    }

    @Test
    fun `REV S2 - the enrol client speaks TLS 1_3 only, with no cleartext spec (PT12, as the link)`() {
        val specs = EnrolClient(log).client(payload).connectionSpecs
        assertEquals(listOf(LINK_CONNECTION_SPEC), specs)
        assertEquals(listOf(TlsVersion.TLS_1_3), specs.flatMap { it.tlsVersions.orEmpty() })
        assertTrue(specs.all { it.isTls }, "no cleartext spec")
    }

    @Test
    fun `SEC S-2 - the enrol client keeps OkHttp's own hostname verifier`() {
        val default = OkHttpClient.Builder().build().hostnameVerifier
        assertSame(default, EnrolClient(log).client(payload).hostnameVerifier)
    }

    @Test
    fun `the pinner holds the payload pins for the payload host only`() {
        val pins = EnrolClient(log).client(payload).certificatePinner.pins
        assertEquals(1, pins.size)
        assertEquals("glasses.example.com", pins.single().pattern)
        assertEquals(payload.pins.single(), pins.single().toString())
    }

    @Test
    fun `prepare signs the proof with the key and builds the T1-23c body`() {
        val ready = checkNotNull(EnrolClient(log).prepare(payload, key("EC")))
        assertTrue(ready.body.contains("\"code\":\"${payload.code}\""))
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `REV S1 - the signature verifies over the prefix, NUL, code and SPKI DER the signer rebuilds`() {
        val key = key("EC")
        val body = checkNotNull(EnrolClient(log).prepare(payload, key)).body
        val spki = Base64.getDecoder().decode(field(body, "spki"))
        assertArrayEquals(key.spkiDer(), spki)
        val message = hex(PROOF_PREFIX_HEX) + field(body, "code").toByteArray(Charsets.US_ASCII) + spki
        assertTrue(verifies(body, message), "signature over the proof bytes")
    }

    @Test
    fun `REV S1 control - the same signature does not verify without the NUL byte or without the code`() {
        val key = key("EC")
        val body = checkNotNull(EnrolClient(log).prepare(payload, key)).body
        val spki = key.spkiDer()
        val prefix = hex(PROOF_PREFIX_HEX)
        val code = payload.code.toByteArray(Charsets.US_ASCII)
        assertFalse(verifies(body, prefix.copyOf(prefix.size - 1) + code + spki), "without the NUL byte")
        assertFalse(verifies(body, prefix + spki), "without the code")
    }

    /** Verifies the body's `signature` over [message] with the public key re-created from the body's `spki`. */
    private fun verifies(
        body: String,
        message: ByteArray,
    ): Boolean {
        val spki = Base64.getDecoder().decode(field(body, "spki"))
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))
        val verifier = Signature.getInstance("SHA256withECDSA").apply { initVerify(publicKey) }
        verifier.update(message)
        return verifier.verify(Base64.getDecoder().decode(field(body, "signature")))
    }

    /** The string value of [name] in the T1.23c body (flat JSON of base64 and base64url strings, no escapes). */
    private fun field(
        body: String,
        name: String,
    ): String = checkNotNull(Regex("\"$name\":\"([A-Za-z0-9+/=_-]+)\"").find(body)) { name }.groupValues[1]

    private fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(HEX_RADIX).toByte() }.toByteArray()

    @Test
    fun `REV N2 - a hand-built code without the shape logs BAD_CODE, not the code, and signs nothing`() {
        val bad = payload.copy(code = "short-code-T123b")
        assertNull(EnrolClient(log).prepare(bad, key("EC")))
        assertEquals(listOf("enrol_prepare outcome=BAD_CODE"), lines)
        assertFalse(lines.any { bad.code in it })
    }

    @Test
    fun `prepare gives null and logs a type name when the key cannot sign`() {
        assertNull(EnrolClient(log).prepare(payload, key("RSA")))
        assertEquals(listOf("enrol_sign failed error=InvalidKeyException", "enrol_prepare outcome=NOT_SIGNED"), lines)
    }

    private companion object {
        const val WAIT_MS = 360_000
        const val EC_BITS = 256 // the JDK default EC size is larger; the request takes a P-256 signature only
        const val RSA_BITS = 2048
        const val HEX_RADIX = 16

        /** `wayfinch-enroll-v1` and one NUL byte, hex written out here (signer brief section 7.1 rule 3). */
        const val PROOF_PREFIX_HEX = "77617966696e63682d656e726f6c6c2d763100"
    }
}
