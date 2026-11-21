// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class LinkRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `attribution and requires rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `several broken rules are all reported`() {
        val broken =
            VALID.copy(
                id = "Even",
                regions = listOf(Region.SYSTEM),
                input = listOf("stop"),
                networkHosts = listOf("*.example.com"),
                hostReasonKeys = mapOf("*.example.com" to "k"),
            )
        val expected =
            setOf(
                ManifestRule.ID_FORMAT,
                ManifestRule.ID_NOT_NEUTRAL,
                ManifestRule.REGION_SYSTEM,
                ManifestRule.INPUT_RESERVED,
                ManifestRule.HOST_WILDCARD,
            )
        assertEquals(expected, validate(broken).map { it.rule }.toSet())
    }

    companion object {
        private val NOT_HTTPS = ManifestRule.ATTRIBUTION_URL_REFUSED

        private fun url(value: String?): ModuleManifest = VALID.copy(attributionUrl = value)

        @JvmStatic
        fun rows(): List<Arguments> = attributionRows() + requiresRows()

        private fun attributionRows(): List<Arguments> =
            listOf(
                row("no attribution url", url(null)),
                row("https url", url("https://example.com/credit")),
                row("https url in capitals", url("HTTPS://example.com/credit")),
                row("https url with a port and a query", url("https://example.com:8443/a?b=c")),
                row("http url", url("http://example.com"), NOT_HTTPS),
                row("ftp url", url("ftp://example.com"), NOT_HTTPS),
                row("scheme-relative url", url("//example.com/credit"), NOT_HTTPS),
                row("https without a host", url("https://"), NOT_HTTPS),
                row("https with a single slash", url("https:/example.com"), NOT_HTTPS),
                row("https opaque form", url("https:example.com"), NOT_HTTPS),
                row("script url", url("javascript:alert(1)"), NOT_HTTPS),
                row("https with user info", url("https://user:pw@example.com"), NOT_HTTPS),
                row("https with a space in the host", url("https://exa mple.com"), NOT_HTTPS),
                row("bare host", url("example.com"), NOT_HTTPS),
                row("empty url", url(""), NOT_HTTPS),
            )

        private fun requiresRows(): List<Arguments> {
            val self = ManifestRule.REQUIRES_SELF
            val duplicate = ManifestRule.REQUIRES_DUPLICATE
            return listOf(
                row("requires nothing", VALID.copy(requires = emptyList())),
                row("requires two modules", VALID.copy(requires = listOf("clock", "date"))),
                row("requires itself", VALID.copy(requires = listOf("weather")), self),
                row("requires a module twice", VALID.copy(requires = listOf("clock", "clock")), duplicate),
                row("requires one of three twice", VALID.copy(requires = listOf("clock", "date", "clock")), duplicate),
                row("requires itself twice", VALID.copy(requires = listOf("weather", "weather")), self, duplicate),
            )
        }
    }
}
