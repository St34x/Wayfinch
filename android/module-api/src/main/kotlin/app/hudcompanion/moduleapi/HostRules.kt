// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

private const val MAX_HOST = 253
private const val MAX_LABEL = 63
private const val MAX_URL = 2048
private const val MAX_PORT_DIGITS = 5
private const val MAX_PORT = 65_535
private const val HTTPS = "https://"
private val LABEL = Regex("[a-z0-9]([a-z0-9-]*[a-z0-9])?")

/**
 * Why [host] is not an exact lower-case ASCII public host name, or null when it is one: a wildcard, a scheme, a path,
 * query or fragment, a port, an IP literal (IPv6, or a last label a resolver may read as a number: all digits or
 * `0x...`), a trailing dot or an empty label. Anything else outside the letters, digits and hyphens of a label, or
 * over the length limits, is [ManifestRule.HOST_FORMAT]. A name with one label, or whose last label is in
 * [NON_PUBLIC_LAST_LABELS] (`localhost`, `local`, `internal`, ...), is [ManifestRule.HOST_NOT_PUBLIC]. Checked in that
 * order; the first match wins. A public name can still resolve to a private address: the HTTP adapter checks the
 * address it got.
 */
internal fun hostRule(host: String): ManifestRule? = structureRule(host) ?: labelRule(host)

private fun structureRule(host: String): ManifestRule? =
    when {
        '*' in host -> ManifestRule.HOST_WILDCARD
        "://" in host -> ManifestRule.HOST_SCHEME
        host.any { it in "/?#" } -> ManifestRule.HOST_PATH
        '[' in host || host.count { it == ':' } > 1 -> ManifestRule.HOST_IP_LITERAL
        ':' in host -> ManifestRule.HOST_PORT
        host.endsWith('.') -> ManifestRule.HOST_TRAILING_DOT
        else -> null
    }

private fun labelRule(host: String): ManifestRule? {
    val labels = host.split('.')
    val last = labels.last().lowercase()
    return when {
        labels.any { it.isEmpty() } -> ManifestRule.HOST_EMPTY_LABEL
        last.all { it in '0'..'9' } || last.startsWith("0x") -> ManifestRule.HOST_IP_LITERAL
        host.length > MAX_HOST || !labels.all(::labelOk) -> ManifestRule.HOST_FORMAT
        labels.size < 2 || last in NON_PUBLIC_LAST_LABELS -> ManifestRule.HOST_NOT_PUBLIC
        else -> null
    }
}

/** The length is checked before the pattern runs. */
private fun labelOk(label: String): Boolean = label.length <= MAX_LABEL && LABEL.matches(label)

/**
 * True for an absolute `https` URL (scheme in any case) made only of printable ASCII characters (the whole text, the
 * scheme included, so no letter that a case-insensitive match would fold into `s` passes) and at most 2048 long, with
 * no user info, an optional port of 1-5 digits worth 1-65535 and a host that passes [hostRule] after lower-casing;
 * false for anything else. The parser is by hand, so the module needs no URL class from the JDK.
 */
internal fun isHttpsUrl(text: String): Boolean {
    val authority = httpsAuthority(text) ?: return false
    val parts = authority.split(':')
    val hostAndPort = parts.size == 2
    val host = if (hostAndPort) parts[0] else authority
    return (!hostAndPort || portOk(parts[1])) && hostRule(host.lowercase()) == null
}

private fun portOk(port: String): Boolean =
    port.length in 1..MAX_PORT_DIGITS && port.all { it in '0'..'9' } && port.toInt() in 1..MAX_PORT

/** What follows `https://` up to the first `/`, `?` or `#`, or null when the text is no such URL or has user info. */
private fun httpsAuthority(text: String): String? {
    if (text.length > MAX_URL || !text.all { it in '!'..'~' } || !text.startsWith(HTTPS, ignoreCase = true)) return null
    val authority = text.drop(HTTPS.length).takeWhile { it !in "/?#" }
    return authority.takeIf { '@' !in authority }
}
