// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

/** The fixed link path on the enrolled server (T1.24, 2026-10-17 note). */
public const val LINK_PATH: String = "/ws"

/**
 * The link URL derived from the stored enrolment origin: `https://h[:p]` -> `wss://h[:p]/ws`, the host in lower case,
 * the port unchanged (443 left out), no query, no fragment. The stored text must already be in the form enrolment
 * accepts (`HttpsOrigin.parse` of `:protocol`, internal there, so the same rule is applied here): `https://`, a host
 * of dot-separated letter/digit/hyphen labels, an optional `:port` 1-65535 without a leading zero, an optional `/`.
 * A host whose last label is all digits or starts with `0x` passes only as four decimal octets 0-255 without leading
 * zeros. Anything else gives null (no decoding, trimming or rewriting: `%2E`, whitespace, `127.1`, `h.`, `@h`,
 * `h:0443`, a backslash, an IPv6 literal), so the link refuses before any DNS lookup (security S-2, T1.24i).
 */
public object LinkUrl {
    /** The `wss://` URL for [origin], or null when [origin] is not a canonical `https` origin. */
    public fun derive(origin: String): String? {
        val authority = origin.takeIf { it.startsWith(SCHEME) }?.substring(SCHEME.length)?.removeSuffix("/")
        val host = authority?.substringBefore(':')
        val port = if (host == authority) null else authority?.substringAfter(':')
        val valid = host != null && validHost(host) && (port == null || validPort(port))
        val shown = port?.takeUnless { it == DEFAULT_PORT }?.let { ":$it" }.orEmpty()
        return if (valid) "wss://${host?.lowercase()}$shown$LINK_PATH" else null
    }

    private fun validPort(text: String): Boolean = PORT.matches(text) && text.toInt() <= MAX_PORT

    private fun validHost(host: String): Boolean {
        val labels = host.split('.')
        val ldh = host.length in 1..MAX_HOST && labels.all { it.length <= MAX_LABEL && LABEL.matches(it) }
        return ldh && (!NUMBER_LABEL.matches(labels.last()) || isDottedQuad(labels))
    }

    private fun isDottedQuad(labels: List<String>): Boolean =
        labels.size == QUAD && labels.all { OCTET.matches(it) && it.toInt() <= MAX_OCTET }

    private const val SCHEME = "https://"
    private const val DEFAULT_PORT = "443"
    private const val MAX_HOST = 253
    private const val MAX_LABEL = 63
    private const val MAX_PORT = 65535
    private const val MAX_OCTET = 255
    private const val QUAD = 4
    private val PORT = Regex("[1-9][0-9]{0,4}")
    private val LABEL = Regex("[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?")
    private val NUMBER_LABEL = Regex("[0-9]+|0[xX].*")
    private val OCTET = Regex("0|[1-9][0-9]{0,2}")
}
