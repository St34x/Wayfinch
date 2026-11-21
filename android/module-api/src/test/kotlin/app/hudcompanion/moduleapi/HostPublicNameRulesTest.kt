// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/** A `networkHosts` entry must be a public-looking name by shape: two labels at least, no local or private suffix. */
class HostPublicNameRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `host shape rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    companion object {
        private val NOT_PUBLIC = ManifestRule.HOST_NOT_PUBLIC

        private fun refused(vararg hosts: String): List<Arguments> =
            hosts.map { row("host '$it' is not a public name", withHost(it), NOT_PUBLIC) }

        private fun accepted(vararg hosts: String): List<Arguments> =
            hosts.map { row("host '$it' is public", withHost(it)) }

        @JvmStatic
        fun rows(): List<Arguments> =
            refused(
                "localhost",
                "foo.localhost",
                "a.b.localhost",
                "intranet",
                "printer",
                "x",
                "printer.local",
                "metadata.example.internal",
                "x.internal",
                "router.localdomain",
                "localhost.localdomain",
                "a.b.localdomain",
                "x.lan",
                "x.home",
                "x.corp",
                "a.home.arpa",
                "x.in-addr.arpa",
                "xn--p1ai",
            ) +
                accepted(
                    "example.com",
                    "localhost.example.com",
                    "local.example.com",
                    "internal-api.example.com",
                    "a.co",
                    "127.0.0.1.example.com",
                    "localdomain.example.com",
                ) +
                listOf(
                    row("Localhost is a format error first", withHost("Localhost"), ManifestRule.HOST_FORMAT),
                    row("localhost with a dot", withHost("localhost."), ManifestRule.HOST_TRAILING_DOT),
                    row("localhost with a port", withHost("localhost:8080"), ManifestRule.HOST_PORT),
                    row("a number stays an ip literal", withHost("2130706433"), ManifestRule.HOST_IP_LITERAL),
                    row("127.0.0.1 stays an ip literal", withHost("127.0.0.1"), ManifestRule.HOST_IP_LITERAL),
                    row("wildcard under localhost", withHost("*.localhost"), ManifestRule.HOST_WILDCARD),
                )
    }
}
