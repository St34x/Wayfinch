// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/** The attribution link is held to the host rules of `networkHosts`; its parser is hand written (no `java.net`). */
class LinkHostRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `link rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    companion object {
        private val NOT_HTTPS = listOf(ManifestRule.ATTRIBUTION_URL_REFUSED)

        private fun link(
            url: String,
            vararg expected: ManifestRule,
        ): Arguments = row("link '${visible(url)}'", VALID.copy(attributionUrl = url), *expected)

        @JvmStatic
        fun rows(): List<Arguments> =
            listOf(
                "https://localhost/credit",
                "https://foo.localhost/",
                "https://intranet/",
                "https://printer.local/",
                "https://127.0.0.1/credit",
                "https://198.51.100.1/credit",
                "https://[::1]/credit",
                "https://[2001:db8::1]:8443/",
                "https://0x7f000001/",
                "https://2130706433/",
                "https://LOCALHOST/",
                "https://example.com./",
            ).map { link(it, NOT_HTTPS.single()) } +
                listOf(
                    "https://example.com:123456/",
                    "https://example.com:/",
                    "https://example.com:80a/",
                    "https://example.com:0/",
                    "https://example.com:00000/",
                    "https://example.com:65536/",
                    "https://example.com:99999/",
                    "https://example.com/é",
                    "https://example.com/a\tb",
                    "https://example.com#a b",
                    "https://" + "a".repeat(2_100) + ".com",
                    "https://example.com/" + "a".repeat(2_100),
                ).map { link(it, NOT_HTTPS.single()) } +
                listOf(
                    link("https://example.com"),
                    link("HTTPS://Example.COM:1/x"),
                    link("https://example.com:65535/a?b=c#d"),
                    link("https://example.com:1/"),
                    link("https://example.com:00443/"),
                    link("https://example.com?q=1"),
                    link("https://example.com#frag"),
                    link("https://sub.example.com:443/%7Euser"),
                )
    }
}
