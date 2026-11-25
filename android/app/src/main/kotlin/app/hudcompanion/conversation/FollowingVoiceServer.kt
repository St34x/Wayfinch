// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

/**
 * A [VoiceServer] over whatever link runs at the time of each call: [linkOf] is read per key request (and per spoken
 * send), and [make] builds the server of a link the first time that link is seen, so a re-enrolment swap that replaced
 * the link sends the next request over the new one and never over the dropped one (one server per link: a server that
 * mirrors the link's session log sets it once per link). No link now: no key (the caller's refused-grant path) and
 * nothing sent. Links are told apart by identity.
 */
internal class FollowingVoiceServer<L : Any>(
    private val linkOf: () -> L?,
    private val make: (L) -> VoiceServer,
) : VoiceServer {
    private var bound: Pair<L, VoiceServer>? = null

    /** The server of the link running now (made on its first use), or null while no link runs. */
    private fun current(): VoiceServer? =
        synchronized(this) {
            linkOf()?.let { now ->
                bound?.takeIf { it.first === now }?.second ?: make(now).also { bound = now to it }
            }
        }

    override suspend fun key(renewal: Boolean): SpeechKey? = current()?.key(renewal)

    override fun sendSpoken(
        text: String,
        sessionId: String,
        audioMs: Long,
    ): String? = current()?.sendSpoken(text, sessionId, audioMs)
}
