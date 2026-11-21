// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.PublicKey
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Date

private const val DAY_MS = 24L * 60 * 60 * 1000

/** The guarded reads, listing and delete of [IdentityEntries] and the order of installed identities, on the JVM. */
class IdentityEntriesTest {
    private val lines = mutableListOf<String>()
    private val log = IdentityLog { lines += it }
    private val notBefore = System.currentTimeMillis() - DAY_MS

    private fun cert(
        commonName: String = "hermeslink device",
        from: Long = notBefore,
        serial: Long = 1,
    ): X509Certificate =
        HeldCertificate
            .Builder()
            .commonName(commonName)
            .serialNumber(serial)
            .validityInterval(from, from + DAY_MS)
            .ecdsa256()
            .build()
            .certificate

    private class FakeEntries(
        private val certificateOf: () -> Certificate? = { null },
        private val createdOf: () -> Date? = { null },
        private val aliasesOf: () -> List<String> = { emptyList() },
        private val deleteOf: () -> Unit = {},
    ) : IdentityEntries {
        override fun aliases(): List<String> = aliasesOf()

        override fun certificate(alias: String): Certificate? = certificateOf()

        override fun created(alias: String): Date? = createdOf()

        override fun delete(alias: String) = deleteOf()
    }

    /** A certificate that is not an `X509Certificate`. */
    private class OtherCertificate : Certificate("X.509") {
        override fun getEncoded(): ByteArray = ByteArray(0)

        override fun verify(key: PublicKey) = Unit

        override fun verify(
            key: PublicKey,
            sigProvider: String,
        ) = Unit

        override fun toString(): String = "other"

        override fun getPublicKey(): PublicKey = throw UnsupportedOperationException()
    }

    private fun installed(
        serial: Long,
        from: Long = notBefore,
        created: Date? = Date(notBefore),
    ) = AliasRead.Installed("serial-$serial", cert(from = from, serial = serial), created)

    @Test
    fun aCertificateThatReadsDecidesBetweenInstalledAndPending() {
        val date = Date(notBefore)
        val read = FakeEntries(certificateOf = { cert() }, createdOf = { date }).read("a", log)
        assertInstanceOf(AliasRead.Installed::class.java, read)
        assertEquals(date, (read as AliasRead.Installed).created)
        val pending = FakeEntries(certificateOf = { cert("hermeslink pending enrolment") })
        assertSame(AliasRead.Pending, pending.read("a", log))
        assertTrue(lines.isEmpty())
    }

    @Test
    fun aNullCertificateAThrowingReadOrACertificateOfAnotherTypeIsUnknown() {
        val other = OtherCertificate()
        assertSame(AliasRead.Unknown, FakeEntries(certificateOf = { null }).read("a", log))
        assertSame(AliasRead.Unknown, FakeEntries(certificateOf = { other }).read("a", log))
        assertSame(AliasRead.Unknown, FakeEntries(certificateOf = { throw ProviderException("x") }).read("a", log))
        assertSame(AliasRead.Unknown, FakeEntries(certificateOf = { throw KeyStoreException("x") }).read("a", log))
        assertEquals(
            listOf("identity read failed error=ProviderException", "identity read failed error=KeyStoreException"),
            lines,
        )
    }

    @Test
    fun aCreationDateReadThatThrowsIsUnknownAndAMissingDateStaysInstalled() {
        val throwing = FakeEntries(certificateOf = { cert() }, createdOf = { throw ProviderException("x") })
        assertSame(AliasRead.Unknown, throwing.read("a", log))
        assertEquals(listOf("identity read failed error=ProviderException"), lines)
        val missing = FakeEntries(certificateOf = { cert() }, createdOf = { null }).read("a", log)
        assertNull((missing as AliasRead.Installed).created)
    }

    @Test
    fun aListingThatThrowsGivesNullAndOneTypeOnlyLine() {
        assertEquals(listOf("a", "b"), FakeEntries(aliasesOf = { listOf("a", "b") }).listLogged(log))
        assertNull(FakeEntries(aliasesOf = { throw ProviderException("secret") }).listLogged(log))
        assertNull(FakeEntries(aliasesOf = { throw KeyStoreException("secret") }).listLogged(log))
        assertEquals(
            listOf("identity list failed error=ProviderException", "identity list failed error=KeyStoreException"),
            lines,
        )
    }

    @Test
    fun aDeleteThatThrowsIsFalseWithTheCallersLineAndASuccessfulOneIsTrueAndSilent() {
        assertTrue(FakeEntries().deleteLogged("a", log, "identity retire failed"))
        assertTrue(lines.isEmpty())
        val provider = FakeEntries(deleteOf = { throw ProviderException("secret") })
        val store = FakeEntries(deleteOf = { throw KeyStoreException("secret") })
        assertFalse(provider.deleteLogged("a", log, "identity retire failed"))
        assertFalse(store.deleteLogged("a", log, "identity abandon"))
        assertEquals(
            listOf("identity retire failed error=ProviderException", "identity abandon error=KeyStoreException"),
            lines,
        )
    }

    @Test
    fun aLaterNotBeforeOutranksALaterCreationDateAndTheCreationDateOutranksTheSerial() {
        val earlierCreated = Date(notBefore)
        val laterCreated = Date(notBefore + 1)
        val laterNotBefore = installed(serial = 1, from = notBefore + 1000, created = earlierCreated)
        val laterCreation = installed(serial = 9, created = laterCreated)
        for (list in listOf(listOf(laterNotBefore, laterCreation), listOf(laterCreation, laterNotBefore))) {
            assertEquals("serial-1", list.maxWithOrNull(newestLast)?.alias)
        }
        val largerSerialEarlier = installed(serial = 9, created = earlierCreated)
        val smallerSerialLater = installed(serial = 2, created = laterCreated)
        val bySerialOnly = listOf(largerSerialEarlier, smallerSerialLater)
        assertEquals("serial-2", bySerialOnly.maxWithOrNull(newestLast)?.alias)
        assertEquals("serial-2", bySerialOnly.reversed().maxWithOrNull(newestLast)?.alias)
    }

    @Test
    fun aMissingCreationDateCountsAsOldestAndTwoMissingDatesFallBackToTheSerial() {
        val dated = installed(serial = 1, created = Date(notBefore))
        val undated = installed(serial = 9, created = null)
        assertEquals("serial-1", listOf(dated, undated).maxWithOrNull(newestLast)?.alias)
        assertEquals("serial-1", listOf(undated, dated).maxWithOrNull(newestLast)?.alias)
        val one = installed(serial = 1, created = null)
        val two = installed(serial = 2, created = null)
        assertEquals("serial-2", listOf(one, two).maxWithOrNull(newestLast)?.alias)
        assertEquals("serial-2", listOf(two, one).maxWithOrNull(newestLast)?.alias)
    }

    @Test
    fun `SEC N-6 - an anonymous exception logs its full type name, never an empty one`() {
        val anonymous = object : KeyStoreException("secret message") {}
        val read = FakeEntries(certificateOf = { throw anonymous }).read("a", log)
        assertSame(AliasRead.Unknown, read)
        assertEquals(listOf("identity read failed error=${anonymous.javaClass.name}"), lines)
        assertTrue(anonymous.javaClass.simpleName.isEmpty(), "the probe needs an empty simple name")
        assertFalse(lines.single().endsWith("error="))
    }
}
