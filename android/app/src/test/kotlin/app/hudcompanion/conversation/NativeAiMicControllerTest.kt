// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.service.LinkChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.430b: the one mic owner reaches the typed conversation: no typed send while the native AI session holds it. */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAiMicControllerTest {
    private val quiet =
        object : ConversationEvents {
            override fun answered(text: String) = Unit

            override fun revoked() = Unit

            override fun linkChanged(change: LinkChange) = Unit
        }

    @Test
    fun `a typed send is refused while the native AI session holds the mic, and nothing is queued`() =
        runTest {
            val link = FakeConversationLink()
            val mic = MicLease()
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val controller = ConversationController(MemoryConversationStore(), scope, quiet, ConversationVoice(mic))
            controller.attach(link)
            link.status.value = LinkStatus(connected = true)
            assertTrue(mic.acquire(MicOwner.NATIVE_AI))
            assertFalse(controller.send("hello", available = true, via = link))
            assertEquals(emptyList<String>(), link.attempts)
            mic.release(MicOwner.NATIVE_AI)
            assertTrue(controller.send("hello", available = true, via = link))
            assertEquals(listOf("hello"), link.sent)
            scope.cancel()
        }
}
