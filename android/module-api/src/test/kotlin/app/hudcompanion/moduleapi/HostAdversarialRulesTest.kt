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

class HostAdversarialRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `adversarial host rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `every bad host of one list is reported, in list order`() {
        val bad = "*.a.com a.com:1 192.0.2.4 a.com. a..com A.com a.com/x https://a.com".split(' ')
        val all = bad + "ok.example.com"
        val manifest = VALID.copy(networkHosts = all, hostReasonKeys = all.associateWith { "k" })
        val expected =
            listOf(
                ManifestRule.HOST_WILDCARD,
                ManifestRule.HOST_PORT,
                ManifestRule.HOST_IP_LITERAL,
                ManifestRule.HOST_TRAILING_DOT,
                ManifestRule.HOST_EMPTY_LABEL,
                ManifestRule.HOST_FORMAT,
                ManifestRule.HOST_PATH,
                ManifestRule.HOST_SCHEME,
            )
        assertEquals(expected, validate(manifest).map { it.rule })
    }

    @Test
    fun `a host of exactly 253 characters is accepted and one of 254 is refused`() {
        val head = "a".repeat(63) + "." + "b".repeat(63) + "." + "c".repeat(63) + "."
        assertEquals(253, (head + "d".repeat(61)).length)
        assertEquals(emptyList<ManifestRule>(), ruleSet(withHost(head + "d".repeat(61))))
        assertEquals(listOf(ManifestRule.HOST_FORMAT), ruleSet(withHost(head + "d".repeat(62))))
    }

    @Test
    fun `a huge host is refused quickly and without an error`() {
        val oneLabel = withHost("a".repeat(1_000_000))
        val manyLabels = withHost("a.".repeat(500_000) + "a")
        val format = listOf(ManifestRule.HOST_FORMAT)
        assertTimeout(Duration.ofSeconds(30), Executable { assertEquals(format, ruleSet(oneLabel)) })
        assertTimeout(Duration.ofSeconds(30), Executable { assertEquals(format, ruleSet(manyLabels)) })
    }

    companion object {
        /** Each word of each text is one host; a host with a space in it is not expressible here. */
        private fun refused(
            rule: ManifestRule,
            vararg texts: String,
        ): List<Arguments> =
            texts.flatMap { it.split(' ') }.map { row("'${visible(it)}' is ${rule.name}", withHost(it), rule) }

        private fun accepted(text: String): List<Arguments> =
            text.split(' ').map { row("'$it' is accepted", withHost(it)) }

        @JvmStatic
        fun rows(): List<Arguments> =
            listOf(wildcardRows(), ipRows(), shapeRows(), nameRows(), unicodeRows(), goodRows()).flatten()

        private fun goodRows(): List<Arguments> =
            accepted(
                "xn--bcher-kva.example example.xn--p1ai 123.example.com 0x.example.com a--b.example.com " +
                    "1-2.example.com a.b.c.d.e.f.g.example.com",
            )

        private fun wildcardRows(): List<Arguments> =
            listOf(
                refused(
                    ManifestRule.HOST_WILDCARD,
                    "* *.com a.*.com a.com.* a*.com *a.com a.c*m **.example.com",
                    "*.example.com:443 *.example.com.",
                ),
                refused(ManifestRule.HOST_FORMAT, "%2a.example.com \uFF0A.example.com"),
            ).flatten()

        private fun ipRows(): List<Arguments> =
            listOf(
                refused(
                    ManifestRule.HOST_IP_LITERAL,
                    "127.0.0.1 0.0.0.0 255.255.255.255 1.2.3 2130706433 017700000001 0177.0.0.1 0x7f.0.0.1",
                    "127.0.0.0x1 0x7f000001 0X7F000001 0x7f.0x0.0x0.0x1 1.0X7F",
                    "[::1] ::1 :: [2001:db8::1] 2001:db8::1 ::ffff:127.0.0.1",
                    "[::ffff:7f00:1] [::1]:443 fe80::1%25eth0",
                ),
                refused(ManifestRule.HOST_TRAILING_DOT, "127.0.0.1. localhost. example.com. example.com.. ."),
                refused(ManifestRule.HOST_PORT, "127.0.0.1:80 user:pw@example.com example.com:"),
            ).flatten()

        private fun shapeRows(): List<Arguments> =
            listOf(
                refused(ManifestRule.HOST_SCHEME, "HTTPS://example.com ws://a.com https://"),
                refused(ManifestRule.HOST_PATH, "//example.com example.com/ example.com/a/b example.com? example.com#"),
                refused(
                    ManifestRule.HOST_PORT,
                    "https:example.com example.com:443 example.com:0 example.com:65536 example.com:abc",
                ),
                refused(ManifestRule.HOST_EMPTY_LABEL, ".a.com a...com a..com"),
                listOf(row("the empty host is HOST_EMPTY_LABEL", withHost(""), ManifestRule.HOST_EMPTY_LABEL)),
            ).flatten()

        private fun nameRows(): List<Arguments> =
            listOf(
                refused(
                    ManifestRule.HOST_FORMAT,
                    "EXAMPLE.COM Example.com exampLe.com XN--80AK6AA92E.COM xn-- - a-.com -a.com a_b.com a+b.com",
                    "a,b.com a;b.com a=b.com a'b.com a\"b.com a(b).com a!b.com a~b.com a&b.com a\$b.com a^b.com",
                    "a|b.com user@example.com example.com\\@evil.com exa%6dple.com a\u007Fb.com example.com\u0000",
                    "example.com\n example.com\t",
                ),
                spaced(),
            ).flatten()

        /** Hosts with a blank character at an end or inside: the space itself cannot sit in a word list. */
        private fun spaced(): List<Arguments> =
            listOf(" example.com", "example.com ", "a b.com", "example.com\u00A0", "\u2007example.com").map {
                row("'${visible(it)}' is HOST_FORMAT", withHost(it), ManifestRule.HOST_FORMAT)
            }

        private fun unicodeRows(): List<Arguments> =
            refused(
                ManifestRule.HOST_FORMAT,
                "\u043F\u0440\u0438\u043C\u0435\u0440.\u0440\u0444 b\u00FCcher.example exam\u200Bple.com",
                "\u0430pi.example.com example\u3002com \uFF45xample.com example.\u0661\u0662\u0663",
                "\uFF11\uFF12\uFF17.\uFF10.\uFF10.\uFF11 \u202Eexample.com",
            )
    }
}
