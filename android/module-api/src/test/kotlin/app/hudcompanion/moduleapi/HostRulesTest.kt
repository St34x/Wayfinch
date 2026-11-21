// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class HostRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `host rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `only the bad host of a list is reported`() {
        val good = "api.example.com"
        val bad = "*.example.org"
        val manifest = VALID.copy(networkHosts = listOf(good, bad), hostReasonKeys = mapOf(good to "k", bad to "k"))
        assertEquals(listOf(ManifestError(ManifestRule.HOST_WILDCARD, "networkHosts", bad)), validate(manifest))
    }

    companion object {
        private val longLabel = "a".repeat(63)
        private val longHost = (1..30).joinToString(".") { "abcdefgh" } + ".com"

        @JvmStatic
        fun rows(): List<Arguments> = goodRows() + structureRows() + labelRows()

        private fun goodRows(): List<Arguments> =
            listOf(
                row("no host", VALID.copy(networkHosts = emptyList(), hostReasonKeys = emptyMap())),
                row("two labels", withHost("example.com")),
                row("subdomain", withHost("api.example.com")),
                row("hyphen and digits", withHost("a-b2.example-3.org")),
                row("a label of 63 characters", withHost("$longLabel.com")),
                row("A-label of an international name", withHost("xn--80ak6aa92e.com")),
            )

        private fun structureRows(): List<Arguments> =
            listOf(
                row("wildcard prefix", withHost("*.example.com"), ManifestRule.HOST_WILDCARD),
                row("wildcard alone", withHost("*"), ManifestRule.HOST_WILDCARD),
                row("wildcard inside", withHost("api.*.com"), ManifestRule.HOST_WILDCARD),
                row("https scheme", withHost("https://example.com"), ManifestRule.HOST_SCHEME),
                row("http scheme", withHost("http://example.com"), ManifestRule.HOST_SCHEME),
                row("port", withHost("example.com:443"), ManifestRule.HOST_PORT),
                row("path", withHost("example.com/v1"), ManifestRule.HOST_PATH),
                row("query", withHost("example.com?x=1"), ManifestRule.HOST_PATH),
                row("fragment", withHost("example.com#a"), ManifestRule.HOST_PATH),
                row("trailing dot", withHost("example.com."), ManifestRule.HOST_TRAILING_DOT),
                row("a dot alone", withHost("."), ManifestRule.HOST_TRAILING_DOT),
            )

        private fun labelRows(): List<Arguments> {
            val ip = ManifestRule.HOST_IP_LITERAL
            val format = ManifestRule.HOST_FORMAT
            val empty = ManifestRule.HOST_EMPTY_LABEL
            return listOf(
                row("IPv4 literal", withHost("192.0.2.7"), ip),
                row("IPv4 as one number", withHost("2130706433"), ip),
                row("IPv4 in hex", withHost("0x7f.1"), ip),
                row("IPv4 short form", withHost("127.1"), ip),
                row("last label digits", withHost("example.123"), ip),
                row("IPv6 in brackets", withHost("[::1]"), ip),
                row("IPv6 bare", withHost("::1"), ip),
                row("empty label inside", withHost("a..example.com"), empty),
                row("empty label first", withHost(".example.com"), empty),
                row("empty host", withHost(""), empty),
                row("upper case", withHost("Example.com"), format),
                row("non-ASCII letter", withHost("exämple.com"), format),
                row("space", withHost("a b.com"), format),
                row("underscore", withHost("a_b.example.com"), format),
                row("user info", withHost("user@example.com"), format),
                row("label starts with a hyphen", withHost("-a.example.com"), format),
                row("label ends with a hyphen", withHost("a-.example.com"), format),
                row("a label of 64 characters", withHost("${longLabel}a.com"), format),
                row("a host over 253 characters", withHost(longHost), format),
            )
        }
    }
}
