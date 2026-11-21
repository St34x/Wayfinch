// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration

class AttributionUrlAdversarialTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `adversarial attribution url rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `a huge https url is judged quickly and without an error`() {
        val longPath = VALID.copy(attributionUrl = "https://example.com/" + "a".repeat(1_000_000))
        val longHost = VALID.copy(attributionUrl = "https://" + "a.".repeat(100_000) + "com")
        assertTimeout(Duration.ofSeconds(30), Executable { validate(longPath) })
        assertTimeout(Duration.ofSeconds(30), Executable { validate(longHost) })
    }

    @Test
    fun `an attribution key without a url and a url without a key are both left alone`() {
        assertEquals(emptyList<ManifestError>(), validate(VALID.copy(attributionUrl = null)))
        assertEquals(emptyList<ManifestError>(), validate(VALID.copy(attributionKey = null)))
    }

    companion object {
        private fun refused(vararg urls: String): List<Arguments> =
            urls.map {
                row("refused '${visible(it)}'", VALID.copy(attributionUrl = it), ManifestRule.ATTRIBUTION_URL_REFUSED)
            }

        private fun accepted(vararg urls: String): List<Arguments> =
            urls.map { row("accepted '${visible(it)}'", VALID.copy(attributionUrl = it)) }

        @JvmStatic
        fun rows(): List<Arguments> = listOf(acceptedRows(), schemeRows(), credentialRows(), malformedRows()).flatten()

        private fun acceptedRows(): List<Arguments> =
            accepted(
                "https://example.com",
                "HTTPS://EXAMPLE.COM",
                "Https://Example.com/Credit",
                "https://example.com/credit?x=1#top",
                "https://example.com:8443/a",
                "https://example.com/%20x",
                "https://xn--80ak6aa92e.com/",
                "https://a.b.example.com/p/q?r=s&t=u",
            )

        private fun schemeRows(): List<Arguments> =
            refused(
                "http://example.com",
                "HTTP://EXAMPLE.COM",
                "hTTp://example.com",
                "javascript:alert(1)",
                "JaVaScRiPt:alert(1)",
                "javascript://example.com/%0Aalert(1)",
                "data:text/html,<script>alert(1)</script>",
                "data:text/html;base64,PHNjcmlwdD4=",
                "file:///etc/passwd",
                "ftp://example.com",
                "intent://example.com#Intent;scheme=https;end",
                "content://example.com/x",
                "//example.com",
                "/credit",
                "example.com",
                "https%3A//example.com",
                "\uFF48ttps://example.com",
                "http\u017F://example.com/",
                "HTTP\u017F://EXAMPLE.COM/",
                "http\u017F://example.com",
                "\u04BBttps://example.com/",
                "ht\u0442ps://example.com/",
                "https\u0301://example.com/",
                "https\uFF1A//example.com/",
                "https:\u2215\u2215example.com/",
                "https://example.com/\u017F",
                "ht\u0000tps://example.com",
            )

        private fun credentialRows(): List<Arguments> =
            refused(
                "https://user@example.com",
                "https://user:pw@example.com",
                "https://:pw@example.com",
                "https://@example.com",
                "https://example.com@evil.example",
                "https://user:pw@example.com@evil.example",
                "https://example.com:443@evil.example",
            )

        private fun malformedRows(): List<Arguments> =
            refused(
                "",
                "   ",
                "https://",
                "https:///path",
                "https:example.com",
                "https:/\\example.com",
                "https:\\\\example.com",
                "https://:443",
                "https://example.com:abc",
                "https://exa_mple.com",
                "https://exa mple.com",
                "https://ex\u00E4mple.com",
                " https://example.com",
                "https://example.com ",
                "https://example.com\n",
                "https://example.com/\u0000",
                "https://example.com\\evil.example",
                "https://example.com/a b",
            )
    }
}
