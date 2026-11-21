// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * What the Hermes row hands to the screen: string resource keys only. No raw code, secret, certificate or status
 * word in a key or in the printed row; two rows never look the same on the Home card.
 */
class LinkRowTextSafetyTest {
    private val forbiddenWords =
        setOf("down", "code", "token", "secret", "password", "pin", "cert", "fingerprint", "denied", "revoked", "lane")

    @Test
    fun `no key is made of a forbidden word and every key is lower-case words only`() {
        LinkRowState.entries.forEach { row ->
            (listOfNotNull(row.word, row.line1, row.line2) + row.id.lowercase()).forEach { key ->
                val parts = key.split('_', '-')
                assertEquals(emptySet<String>(), parts.toSet().intersect(forbiddenWords), "$row: $key")
                assertFalse(key.any { it.isDigit() || it.isWhitespace() || it == '%' || it == '$' }, "$row: $key")
            }
        }
    }

    @Test
    fun `the printed name of a row or a read carries no stored value`() {
        EnrolState.entries.forEach { assertFalse(it.toString().any { c -> c.isDigit() }, "$it") }
        LinkRowState.entries.forEach { assertFalse(it.toString().any { c -> c.isDigit() }, "$it") }
        val facts = EnrolRead.Facts(enrolled = true, revoked = false)
        assertEquals("Facts(enrolled=true, revoked=false)", facts.toString())
    }

    @Test
    fun `two rows never share both the card word and the first line`() {
        val pairs = LinkRowState.entries.map { it.word to it.line1 }
        assertEquals(pairs.size, pairs.toSet().size, "$pairs")
    }

    @Test
    fun `a second line exists only where the spec gives the next step`() {
        val withNext = LinkRowState.entries.filter { it.line2 != null }
        val hops =
            setOf(
                LinkRowState.NO_NETWORK,
                LinkRowState.PORTAL,
                LinkRowState.DNS,
                LinkRowState.UNREACHABLE,
                LinkRowState.BUSY,
                LinkRowState.UNVERIFIED,
            )
        assertEquals(hops + setOf(LinkRowState.ELSEWHERE, LinkRowState.REFUSED), withNext.toSet())
        assertNull(LinkRowState.UP.line2)
        assertNull(LinkRowState.CONNECTING.line2)
    }
}
