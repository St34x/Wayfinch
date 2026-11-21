// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Date

private const val DAY_MS = 24L * 60 * 60 * 1000

/** The order of installed identities on the JVM: the serial decides when `notBefore` and creation date are equal. */
class NewestLastTest {
    private val notBefore = System.currentTimeMillis() - DAY_MS
    private val created = Date(notBefore)

    private fun installed(serial: Long): AliasRead.Installed {
        val cert =
            HeldCertificate
                .Builder()
                .serialNumber(serial)
                .validityInterval(notBefore, notBefore + DAY_MS)
                .ecdsa256()
                .build()
                .certificate
        return AliasRead.Installed("serial-$serial", cert, created)
    }

    @Test
    fun equalNotBeforeAndCreationDateKeepTheLargerSerialInBothListOrders() {
        val one = installed(1)
        val two = installed(2)
        assertEquals("serial-2", listOf(one, two).maxWithOrNull(newestLast)?.alias)
        assertEquals("serial-2", listOf(two, one).maxWithOrNull(newestLast)?.alias)
    }
}
