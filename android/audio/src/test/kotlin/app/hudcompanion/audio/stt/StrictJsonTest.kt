// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class StrictJsonTest {
    @Test
    fun `values of every kind are read`() {
        val parsed = StrictJson.parse("""{"a":[1,-2.5e1,true,false,null,"x\u0041\n"],"b":{}}""")
        val expected = mapOf("a" to listOf(1.0, -25.0, true, false, null, "xA\n"), "b" to emptyMap<String, Any?>())
        assertEquals(expected, parsed)
    }

    @Test
    fun `malformed text is refused`() {
        val bad = listOf("", "{", """{"a"}""", """{"a":1,}""", "[1 2]", "tru", """"\x"""", "{} {}", "01", "-", "1.")
        for (text in bad) {
            assertThrows(IllegalArgumentException::class.java, { StrictJson.parse(text) }, text)
        }
    }

    @Test
    fun `nesting up to the limit is read and one level deeper is refused`() {
        val max = SonioxFields.MAX_JSON_DEPTH
        StrictJson.parse("[".repeat(max) + "]".repeat(max))
        val deep = "[".repeat(max + 1) + "]".repeat(max + 1)
        assertThrows(IllegalArgumentException::class.java) { StrictJson.parse(deep) }
    }
}
