// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The dictation's voice server over the running link: after a re-enrolment swap replaced the link, the next key goes
 * over the new link and the dropped one hears nothing more; the same link keeps its one server; with no link running
 * there is no key and nothing is built. Planted negative: a server bound to the first link (the shape before) keeps
 * asking the dropped link after the swap.
 */
class FollowingVoiceServerTest {
    /** A fake link's server: every key request and spoken send is listed under the link's name. */
    private class LinkServer(
        private val name: String,
        private val calls: MutableList<String>,
    ) : VoiceServer {
        override suspend fun key(renewal: Boolean): SpeechKey {
            calls += "$name:key:$renewal"
            return SpeechKey(name, "wss://stt.example.com", "plantedvalue", CAP_MS, "model")
        }

        override fun sendSpoken(
            text: String,
            sessionId: String,
            audioMs: Long,
        ): String {
            calls += "$name:spoken"
            return "id"
        }
    }

    private val calls = mutableListOf<String>()
    private val made = mutableListOf<String>()
    private var running: String? = "old"

    private fun following() =
        FollowingVoiceServer({ running }) { link: String ->
            made += link
            LinkServer(link, calls)
        }

    @Test
    fun `after a swap the next key goes over the new link and the dropped link hears nothing more`() {
        val server = following()
        assertEquals("old", runBlocking { server.key(false) }?.sessionId)
        running = "new" // the swap dropped the old key's link and started the new one
        assertEquals("new", runBlocking { server.key(false) }?.sessionId)
        assertEquals("new", runBlocking { server.key(true) }?.sessionId, "a renewal goes over the new link too")
        assertEquals(listOf("old:key:false", "new:key:false", "new:key:true"), calls)
        assertEquals(listOf("old", "new"), made, "one server per link, each made once")

        // planted negative: the link read once at bind time (the wiring before) keeps the dropped one
        running = "old"
        val readOnce = running
        val fixed = FollowingVoiceServer({ readOnce }) { link: String -> LinkServer(link, calls) }
        running = "new"
        assertEquals("old", runBlocking { fixed.key(false) }?.sessionId, "a link read once never follows the swap")
    }

    @Test
    fun `the same link keeps its one server across keys and spoken sends`() {
        val server = following()
        runBlocking { server.key(false) }
        runBlocking { server.key(true) }
        server.sendSpoken("words", "s1", 0L)
        assertEquals(listOf("old"), made, "the server of a link is made once")
        assertEquals(listOf("old:key:false", "old:key:true", "old:spoken"), calls)
    }

    @Test
    fun `while no link runs there is no key, no send and nothing is built`() {
        running = null // between the swap's drop and the new start
        val server = following()
        assertNull(runBlocking { server.key(false) })
        assertNull(server.sendSpoken("words", "s1", 0L))
        assertEquals(emptyList<String>(), made)
        running = "new"
        assertEquals("new", runBlocking { server.key(false) }?.sessionId, "the link that runs at the next tap")
    }

    private companion object {
        const val CAP_MS = 60_000L
    }
}
