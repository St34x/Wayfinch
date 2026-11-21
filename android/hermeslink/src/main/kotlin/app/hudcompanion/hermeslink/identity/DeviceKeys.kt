// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.ByteArrayInputStream
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.security.auth.x500.X500Principal

internal const val KEYSTORE = "AndroidKeyStore"
private const val ALIAS_PREFIX = "hermeslink-id-"
private const val ALIAS_RANDOM_BYTES = 16
internal val pendingSubject: X500Principal = X500Principal("CN=hermeslink pending enrolment")

/** Creates the key pair for one spec. The seam lets a test force `StrongBoxUnavailableException`. */
public fun interface EcKeyGenerator {
    public fun generate(spec: KeyGenParameterSpec): KeyPair
}

/** One enrolment attempt's key: the SPKI DER to send and a signer. [toString] shows the level only. */
public class EnrolmentKey internal constructor(
    public val alias: String,
    public val level: KeyLevel,
    private val pair: KeyPair,
) {
    /** The SubjectPublicKeyInfo DER of the key (a copy). */
    public fun spkiDer(): ByteArray = pair.public.encoded.copyOf()

    /** SHA256withECDSA over exactly [bytes], DER-encoded. Throws `GeneralSecurityException` when the Keystore fails. */
    public fun sign(bytes: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private)
            update(bytes)
            sign()
        }

    override fun toString(): String = "EnrolmentKey(level=$level)"
}

/**
 * The result of [DeviceKeys.newEnrolmentKey]. A refused or failed attempt leaves no key behind unless its certificate
 * read or its delete fails; such a key is never an identity, and the next [InstallResult.INSTALLED] retires it.
 */
public sealed interface KeyAttempt {
    public class Created(
        public val key: EnrolmentKey,
    ) : KeyAttempt

    public data class Refused(
        public val level: KeyLevel,
    ) : KeyAttempt

    public data class Failed(
        public val errorType: String,
    ) : KeyAttempt
}

/**
 * The result of [DeviceKeys.install]; anything but [INSTALLED] changed nothing. [PENDING_SUBJECT]: the certificate
 * carries the subject reserved for a pending attempt, so once installed it would look pending.
 */
public enum class InstallResult {
    INSTALLED,
    NOT_A_CERTIFICATE,
    NO_SUCH_KEY,
    KEY_MISMATCH,
    PENDING_SUBJECT,
    STORE_FAILED,
}

/**
 * The phone's identity keys in the `AndroidKeyStore`: a fresh non-exportable EC P-256 key under a fresh random alias
 * per enrolment attempt (sign only, digests NONE and SHA-256, no user authentication, StrongBox first). The installed
 * alias stays the active identity until another attempt's certificate is installed. [entries] is the seam for the
 * Keystore listing, certificate read, creation date and delete.
 */
public class DeviceKeys internal constructor(
    private val policy: KeyLevelPolicy,
    private val log: IdentityLog,
    private val entries: IdentityEntries,
    private val generator: EcKeyGenerator = EcKeyGenerator(::generateInKeyStore),
) {
    public constructor(
        policy: KeyLevelPolicy,
        log: IdentityLog,
        generator: EcKeyGenerator = EcKeyGenerator(::generateInKeyStore),
    ) : this(policy, log, KeystoreEntries(), generator)

    private val keyStore: KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    /** A fresh key under a fresh alias; see [KeyAttempt] for what a refused or failed attempt leaves behind. */
    public fun newEnrolmentKey(): KeyAttempt {
        val alias = ALIAS_PREFIX + randomHex()
        val attempt =
            try {
                createOrFail(alias)
            } catch (e: ProviderException) {
                KeyAttempt.Failed(typeName(e))
            }
        if (attempt !is KeyAttempt.Created) abandon(alias)
        if (attempt is KeyAttempt.Failed) log.line("identity key failed error=${attempt.errorType}")
        return attempt
    }

    /**
     * The commit point of an enrolment: `setKeyEntry(alias, key, null, [cert])`, only when the certificate's public key
     * equals the key's SPKI. After [InstallResult.INSTALLED] every other identity alias (an older installed identity
     * and any pending attempt, read or not) is deleted, so a failure after this call cannot fall back to the old
     * identity. A listing or delete that fails there is logged and never thrown (the commit stands); the next
     * [activeAlias] retries an installed alias, the next install any other.
     */
    public fun install(
        alias: String,
        certDer: ByteArray,
    ): InstallResult {
        val cert = certificateOrNull(certDer, log)
        val result = if (cert == null) InstallResult.NOT_A_CERTIFICATE else storeChain(alias, cert)
        if (result == InstallResult.INSTALLED) {
            entries.ours(log)?.filter { it != alias }?.forEach(::retire)
        }
        log.line("identity install result=$result")
        return result
    }

    /**
     * Deletes a pending attempt's key: only an alias whose certificate reads with the pending subject. The installed
     * identity, aliases this class did not create and an alias whose certificate cannot be read (or is null) are kept.
     */
    public fun abandon(alias: String) {
        if (alias.startsWith(ALIAS_PREFIX) && entries.read(alias, log) == AliasRead.Pending) {
            entries.deleteLogged(alias, log, "identity abandon")
        }
    }

    /**
     * The installed identity: the newest alias by [newestLast] (the latest `notBefore`, then the later Keystore
     * creation date, then the larger serial). Any other installed alias (left by a crash or a failed delete inside
     * [install]) is deleted here. Null before the first enrolment **and** whenever the listing or any alias of ours
     * cannot be read (a read that throws or a null certificate); then nothing is deleted. A caller must never read
     * null as "never enrolled", and null may be temporary: an alias deleted between the listing and its read (an
     * `abandon` or a retire elsewhere; this class has no lock) reads as unknown for that one call, so a caller
     * re-reads after an enrolment ends instead of acting on one null.
     */
    public fun activeAlias(): String? {
        val reads = entries.ours(log)?.map { entries.read(it, log) }
        if (reads == null || reads.any { it == AliasRead.Unknown }) return null
        val installed = reads.filterIsInstance<AliasRead.Installed>()
        val newest = installed.maxWithOrNull(newestLast)?.alias
        installed.filter { it.alias != newest }.forEach { retire(it.alias) }
        return newest
    }

    /**
     * T1.371, a revocation's wipe: deletes every identity alias of ours that is not a pending attempt (installed ones
     * and ones whose certificate cannot be read), so the revoked identity cannot sign again. True when the listing
     * worked and every such delete did; a failure is logged, never thrown. A pending attempt has no certificate the
     * server accepts and is left to its own attempt.
     */
    public fun wipeIdentity(): Boolean {
        val stale = entries.ours(log)?.filter { entries.read(it, log) != AliasRead.Pending } ?: return false
        val gone = stale.map { entries.deleteLogged(it, log, "identity wipe failed") }.all { it }
        if (gone) log.line("identity wiped")
        return gone
    }

    private fun createOrFail(alias: String): KeyAttempt =
        try {
            create(alias)
        } catch (e: GeneralSecurityException) {
            KeyAttempt.Failed(typeName(e))
        }

    private fun create(alias: String): KeyAttempt {
        val pair =
            try {
                generator.generate(enrolmentSpec(alias, strongBox = true))
            } catch (e: StrongBoxUnavailableException) {
                log.line("identity strongbox unavailable error=${typeName(e)}")
                generator.generate(enrolmentSpec(alias, strongBox = false))
            }
        val level = levelOf(pair)
        val accepted = policy.accepts(level)
        log.line("identity key level=$level accepted=$accepted")
        return if (accepted) KeyAttempt.Created(EnrolmentKey(alias, level, pair)) else KeyAttempt.Refused(level)
    }

    private fun replaceChain(
        alias: String,
        cert: X509Certificate,
    ): InstallResult {
        val entry = keyStore.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
        val result =
            when {
                entry == null || !alias.startsWith(ALIAS_PREFIX) -> InstallResult.NO_SUCH_KEY
                !cert.publicKey.encoded.contentEquals(entry.certificate.publicKey.encoded) -> InstallResult.KEY_MISMATCH
                cert.subjectX500Principal == pendingSubject -> InstallResult.PENDING_SUBJECT
                else -> InstallResult.INSTALLED
            }
        if (result == InstallResult.INSTALLED && entry != null) {
            keyStore.setKeyEntry(alias, entry.privateKey, null, arrayOf(cert))
        }
        return result
    }

    private fun storeChain(
        alias: String,
        cert: X509Certificate,
    ): InstallResult =
        try {
            replaceChain(alias, cert)
        } catch (e: GeneralSecurityException) {
            log.line("identity install error=${typeName(e)}")
            InstallResult.STORE_FAILED
        }

    /** Deletes a stale identity alias. A failure is logged, never thrown; the next [activeAlias] tries again. */
    private fun retire(alias: String) {
        if (entries.deleteLogged(alias, log, "identity retire failed")) log.line("identity retired stale")
    }
}

/** Our identity aliases, or null when the listing fails (logged as `identity list failed`). */
private fun IdentityEntries.ours(log: IdentityLog): List<String>? =
    listLogged(log)?.filter { it.startsWith(ALIAS_PREFIX) }

private fun certificateOrNull(
    der: ByteArray,
    log: IdentityLog,
): X509Certificate? =
    try {
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as? X509Certificate
    } catch (e: CertificateException) {
        log.line("identity install error=${typeName(e)}")
        null
    }

private fun levelOf(pair: KeyPair): KeyLevel {
    val info = KeyFactory.getInstance(pair.private.algorithm, KEYSTORE).getKeySpec(pair.private, KeyInfo::class.java)
    return when (info.securityLevel) {
        KeyProperties.SECURITY_LEVEL_STRONGBOX -> KeyLevel.STRONGBOX
        KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> KeyLevel.TEE
        KeyProperties.SECURITY_LEVEL_SOFTWARE -> KeyLevel.SOFTWARE
        else -> KeyLevel.UNKNOWN
    }
}

private fun enrolmentSpec(
    alias: String,
    strongBox: Boolean,
): KeyGenParameterSpec =
    KeyGenParameterSpec
        .Builder(alias, KeyProperties.PURPOSE_SIGN)
        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
        .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
        .setUserAuthenticationRequired(false)
        .setCertificateSubject(pendingSubject)
        .setIsStrongBoxBacked(strongBox)
        .build()

private fun generateInKeyStore(spec: KeyGenParameterSpec): KeyPair =
    KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).run {
        initialize(spec)
        generateKeyPair()
    }

private fun randomHex(): String =
    ByteArray(ALIAS_RANDOM_BYTES).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
