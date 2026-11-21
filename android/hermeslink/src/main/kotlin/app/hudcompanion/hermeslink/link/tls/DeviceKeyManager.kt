// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.security.auth.x500.X500Principal

/**
 * Offers the device identity [alias] only to a server whose CertificateRequest names the device CA among its `issuers`
 * (SAT-PL-50). Any other request, or one without issuers, gets no client certificate. Never a server key. The device CA
 * is the issuer of [leaf] (`chain[0]`, the certificate the device CA issued at enrolment), so it needs no other source.
 */
public class DeviceKeyManager(
    private val alias: String,
    private val chain: List<X509Certificate>,
    private val key: PrivateKey,
) : X509ExtendedKeyManager() {
    init {
        require(alias.isNotEmpty() && chain.isNotEmpty()) { "no identity" }
    }

    /** The certificate this key manager sends; its `notAfter` is the one the link checks (SAT-PL-55). */
    public val leaf: X509Certificate = chain.first()

    private val deviceCa: X500Principal = leaf.issuerX500Principal

    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? = aliasFor(keyType, issuers)

    override fun chooseEngineClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?,
    ): String? = aliasFor(keyType, issuers)

    override fun getClientAliases(
        keyType: String?,
        issuers: Array<out Principal>?,
    ): Array<String>? = aliasFor(keyType?.let { arrayOf(it) }, issuers)?.let { arrayOf(it) }

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
        if (alias == this.alias) chain.toTypedArray() else null

    override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == this.alias) key else null

    override fun getServerAliases(
        keyType: String?,
        issuers: Array<out Principal>?,
    ): Array<String>? = null

    override fun chooseServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? = null

    override fun chooseEngineServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?,
    ): String? = null

    private fun aliasFor(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
    ): String? {
        val caNamed = issuers?.any { it is X500Principal && it == deviceCa } == true
        val typeOk = keyType == null || key.algorithm in keyType
        return if (caNamed && typeOk) alias else null
    }
}
