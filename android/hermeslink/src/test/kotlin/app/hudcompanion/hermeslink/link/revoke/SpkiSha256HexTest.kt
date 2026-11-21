// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.revoke

import okhttp3.tls.HeldCertificate
import okio.ByteString.Companion.toByteString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val CERTS = 48
private const val HEX_LENGTH = 64

/** The identity form of a certificate that [RevokeWiring.remember] records and the enrolment's flag clear takes. */
class SpkiSha256HexTest {
    private fun expected(cert: HeldCertificate): String =
        cert.certificate.publicKey.encoded
            .toByteString()
            .sha256()
            .hex()

    @Test
    fun theIdentityIsTheLowerCaseSha256HexOfTheSubjectPublicKeyInfoWithEveryLeadingZeroKept() {
        var withLeadingZeroNibble = 0
        repeat(CERTS) {
            val cert = HeldCertificate.Builder().build()
            val hex = spkiSha256Hex(cert.certificate)
            assertEquals(expected(cert), hex)
            assertEquals(HEX_LENGTH, hex.length, "length of $hex")
            assertTrue(hex.all { it in '0'..'9' || it in 'a'..'f' }, "lower-case hex: $hex")
            if (hex.chunked(2).any { it.startsWith("0") }) withLeadingZeroNibble++
        }
        assertTrue(withLeadingZeroNibble > 0, "the sample holds a byte below 0x10, so a dropped zero shows")
    }

    @Test
    fun theIdentityIgnoresTheCertificateAroundTheKey() {
        val keys = HeldCertificate.Builder().build()
        val again =
            HeldCertificate
                .Builder()
                .keyPair(keys.keyPair)
                .commonName("another-name")
                .build()
        assertEquals(spkiSha256Hex(keys.certificate), spkiSha256Hex(again.certificate))
        val other = HeldCertificate.Builder().build()
        assertTrue(spkiSha256Hex(keys.certificate) != spkiSha256Hex(other.certificate), "two keys, two identities")
    }
}
