// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Date

/**
 * The Keystore listing, and the reads and delete of one identity alias. The seam lets a test make one of them throw.
 */
internal interface IdentityEntries {
    /** Every alias in the Keystore (`KeyStore.aliases`), unfiltered. */
    fun aliases(): List<String>

    fun certificate(alias: String): Certificate?

    /** The Keystore creation date of the entry (`KeyStore.getCreationDate`); null when the Keystore has none. */
    fun created(alias: String): Date?

    fun delete(alias: String)
}

internal class KeystoreEntries : IdentityEntries {
    private val keyStore: KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    override fun aliases(): List<String> = keyStore.aliases().toList()

    override fun certificate(alias: String): Certificate? = keyStore.getCertificate(alias)

    override fun created(alias: String): Date? = keyStore.getCreationDate(alias)

    override fun delete(alias: String) {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }
}

/**
 * What a guarded read found. Only a certificate that reads decides: [Installed] when its subject is not the pending
 * subject, [Pending] when it is; a read that throws or a null certificate (no entry included) is [Unknown].
 */
internal sealed interface AliasRead {
    class Installed(
        val alias: String,
        val cert: X509Certificate,
        val created: Date?,
    ) : AliasRead

    data object Pending : AliasRead

    data object Unknown : AliasRead
}

/**
 * The order of installed identities, newest last: the later `notBefore`, then the later Keystore creation date (a
 * missing date counts as oldest), then the larger serial. The winner does not depend on the order of `aliases()`.
 */
internal val newestLast: Comparator<AliasRead.Installed> =
    compareBy<AliasRead.Installed>({ it.cert.notBefore }, { it.created }, { it.cert.serialNumber })

/** [AliasRead.Unknown] unless an X.509 certificate reads: `abandon` keeps such an alias, `activeAlias` is then null. */
internal fun IdentityEntries.read(
    alias: String,
    log: IdentityLog,
): AliasRead =
    guarded<AliasRead>(log, "identity read failed", AliasRead.Unknown) {
        val cert = certificate(alias) as? X509Certificate
        when {
            cert == null -> AliasRead.Unknown
            cert.subjectX500Principal == pendingSubject -> AliasRead.Pending
            else -> AliasRead.Installed(alias, cert, created(alias))
        }
    }

/** The Keystore aliases; a Keystore error is logged as `identity list failed` with its type name and gives null. */
internal fun IdentityEntries.listLogged(log: IdentityLog): List<String>? =
    guarded<List<String>?>(log, "identity list failed", null) { aliases() }

/** Deletes [alias]; a Keystore error is logged as [failure] with its type name, never thrown. True when it is gone. */
internal fun IdentityEntries.deleteLogged(
    alias: String,
    log: IdentityLog,
    failure: String,
): Boolean =
    guarded(log, failure, false) {
        delete(alias)
        true
    }

/**
 * Runs one Keystore call; a checked Keystore error or the runtime `ProviderException` is logged as [failure] with its
 * type name and becomes [fallback]. One catch per function (KB `detekt-unreachable-catch-block-jdk-types.md`).
 */
private inline fun <T> guarded(
    log: IdentityLog,
    failure: String,
    fallback: T,
    call: () -> T,
): T =
    try {
        providerGuarded(log, failure, fallback, call)
    } catch (e: GeneralSecurityException) {
        log.line("$failure error=${typeName(e)}")
        fallback
    }

private inline fun <T> providerGuarded(
    log: IdentityLog,
    failure: String,
    fallback: T,
    call: () -> T,
): T =
    try {
        call()
    } catch (e: ProviderException) {
        log.line("$failure error=${typeName(e)}")
        fallback
    }
