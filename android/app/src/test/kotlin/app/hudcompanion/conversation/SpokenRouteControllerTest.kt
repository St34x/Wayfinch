// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkReply
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutKind
import app.hudcompanion.service.LinkChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * T1.455: the conversation routes each reply by the voice agent's word: the turn's own, late (list only), typed or
 * started by the agent (list only; drawn too only with the page switch `glasses.reply_page` on, as the rigs run).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpokenRouteControllerTest {
    @Test
    fun `a late, a typed and an agent-started answer are listed but never drawn, the turn's own is neither`() =
        runTest {
            val drawn = mutableListOf<String>()
            val events =
                object : ConversationEvents {
                    override fun answered(text: String) {
                        drawn += text
                    }

                    override fun revoked() = Unit

                    override fun linkChanged(change: LinkChange) = Unit
                }
            val link =
                object : ConversationLink by FakeConversationLink() {
                    val feed = kotlinx.coroutines.channels.Channel<LinkReply>(16)
                    override val replies: Flow<LinkReply> = feed.receiveAsFlow()
                }
            val routes = mapOf("TURN" to SpokenRoute.TURN, "LATE" to SpokenRoute.LATE)
            val store = MemoryConversationStore()
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val voice = ConversationVoice(MicLease()) { routes[it.corr] ?: SpokenRoute.NONE }
            val controller = ConversationController(store, scope, events, voice)
            controller.attach(link)
            listOf("TURN" to "own", "LATE" to "late", "TYPED9" to "typed", null to "notice").forEach { (corr, text) ->
                link.feed.trySend(LinkReply(corr, MsgOutBody(MsgOutKind.ANSWER, text, "chat", true)))
            }
            assertEquals(emptyList<String>(), drawn, "the reply notification is their way to the glasses")
            assertEquals(listOf("late", "typed", "notice"), store.value.entries.map { it.text })
            scope.cancel()
        }
}
