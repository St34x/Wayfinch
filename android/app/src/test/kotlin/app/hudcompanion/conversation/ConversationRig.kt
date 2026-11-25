// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutKind
import app.hudcompanion.service.LinkChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val WAIT_MS = 5_000L
private const val POLL_MS = 5L
private const val SETTLE_MS = 50L

/** A [ConversationLink] the test drives: [attempts] is every `send` call, [sent] the ones a welcomed link took. */
internal class FakeConversationLink : ConversationLink {
    val status = MutableStateFlow(LinkStatus())
    val inbound = Channel<MsgOutBody>(Channel.UNLIMITED)
    val lanes = Channel<LaneRefusal>(Channel.UNLIMITED)
    val attempts = CopyOnWriteArrayList<String>()
    val sent = CopyOnWriteArrayList<String>()

    /** How many times `messages` was collected: the real flow is single-collector, a second one steals frames. */
    val messageCollectors = AtomicInteger()
    private val ids = AtomicInteger()

    override val state: StateFlow<LinkStatus> = status
    override val messages: Flow<MsgOutBody> = inbound.receiveAsFlow().onStart { messageCollectors.incrementAndGet() }
    override val refusals: Flow<LaneRefusal> = lanes.receiveAsFlow()

    override fun send(text: String): String? {
        attempts += text
        if (!status.value.connected) return null
        sent += text
        return "id${ids.incrementAndGet()}"
    }

    fun answer(text: String) {
        inbound.trySend(MsgOutBody(MsgOutKind.ANSWER, text, "chat", true))
    }
}

/** The controller over a [FakeConversationLink] on a one-thread "main"; the events record what the list held then. */
internal class ConversationRig {
    val link = FakeConversationLink()
    val store = MemoryConversationStore()
    val answers = CopyOnWriteArrayList<String>()
    val listAtAnswer = CopyOnWriteArrayList<List<ConversationEntry>>()
    val revokedCalls = AtomicInteger()
    val changes = CopyOnWriteArrayList<LinkChange>()
    val listAtChange = CopyOnWriteArrayList<List<ConversationEntry>>()

    /** What the watcher does when it is told of a change: a test sets a throw here. */
    @Volatile
    var onChange: () -> Unit = {}

    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
    private val scope = CoroutineScope(SupervisorJob() + mainExecutor.asCoroutineDispatcher())
    val controller =
        ConversationController(
            store,
            scope,
            object : ConversationEvents {
                override fun answered(text: String) {
                    listAtAnswer += store.value.entries
                    answers += text
                }

                override fun revoked() {
                    revokedCalls.incrementAndGet()
                }

                override fun linkChanged(change: LinkChange) {
                    changes += change
                    listAtChange += store.value.entries
                    onChange()
                }
            },
            ConversationVoice(replyPage = { true }), // these tests watch every typed answer reach the owner
        )

    val entries: List<ConversationEntry> get() = store.value.entries

    /** The link is attached and welcomed; the state collector has seen it. */
    fun up() {
        controller.attach(link)
        link.status.value = LinkStatus(connected = true)
        await("the state sees the link") { store.value.link.connected }
    }

    fun exchange(
        question: String,
        answer: String,
    ) {
        check(controller.send(question, available = true, via = link)) { "send refused" }
        link.answer(answer)
        await("answer listed") { entries.lastOrNull() == ConversationEntry(answer, false) }
    }

    fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS)
        while (!condition() && System.nanoTime() < until) Thread.sleep(POLL_MS)
        check(condition()) { "timed out: $what" }
    }

    /** Lets everything queued on main run (the collectors react to what the test emitted before). */
    fun settle() {
        mainExecutor.submit {}.get(WAIT_MS, TimeUnit.MILLISECONDS)
        Thread.sleep(SETTLE_MS)
        mainExecutor.submit {}.get(WAIT_MS, TimeUnit.MILLISECONDS)
    }

    fun close() {
        scope.cancel()
        mainExecutor.shutdownNow()
    }
}
