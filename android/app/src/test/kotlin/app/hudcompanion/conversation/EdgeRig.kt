// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.service.LinkChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val EDGE_WAIT_MS = 5_000L
private const val EDGE_POLL_MS = 5L
private const val EDGE_SETTLE_MS = 50L

/**
 * A controller on a one-thread "main" whose queue the test can hold ([blockMain]) to put two events in a chosen order,
 * with owner callbacks the test can make throw; an exception that escapes a collector lands in [uncaught] (on a phone
 * it would reach the process's uncaught-exception handler).
 */
internal class EdgeRig {
    val link = FakeConversationLink()
    val store = MemoryConversationStore()
    val answers = CopyOnWriteArrayList<String>()
    val changes = CopyOnWriteArrayList<LinkChange>()
    val revokedCalls = AtomicInteger()
    val uncaught = CopyOnWriteArrayList<Throwable>()

    @Volatile
    var onAnswer: (String) -> Unit = {}

    @Volatile
    var onRevoked: () -> Unit = {}

    @Volatile
    var onChange: (LinkChange) -> Unit = {}

    private val mainExecutor =
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "edge-main").also { thread -> thread.setUncaughtExceptionHandler { _, e -> uncaught += e } }
        }
    private val scope = CoroutineScope(SupervisorJob() + mainExecutor.asCoroutineDispatcher())

    val controller =
        ConversationController(
            store,
            scope,
            object : ConversationEvents {
                override fun answered(text: String) {
                    answers += text
                    onAnswer(text)
                }

                override fun revoked() {
                    revokedCalls.incrementAndGet()
                    onRevoked()
                }

                override fun linkChanged(change: LinkChange) {
                    changes += change
                    onChange(change)
                }
            },
            ConversationVoice(replyPage = { true }), // these tests watch every typed answer reach the owner
        )

    val entries: List<ConversationEntry> get() = store.value.entries

    /** [on] is attached and welcomed; the state collector has seen it. */
    fun up(on: FakeConversationLink = link) {
        controller.attach(on)
        on.status.value = LinkStatus(connected = true)
        await("the state sees the link") { store.value.link.connected }
    }

    /** One question out and its answer in; both listed. */
    fun exchange(
        question: String,
        answer: String,
        on: FakeConversationLink = link,
    ) {
        check(controller.send(question, available = true, via = on)) { "send refused" }
        on.answer(answer)
        await("answer listed") { entries.lastOrNull() == ConversationEntry(answer, false) }
    }

    /** Queues [block] on "main" without waiting. */
    fun postMain(block: () -> Unit) = mainExecutor.execute { block() }

    /** Holds the "main" queue until the returned function is called; everything queued meanwhile runs in order. */
    fun blockMain(): () -> Unit {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        mainExecutor.execute {
            started.countDown()
            release.await(EDGE_WAIT_MS, TimeUnit.MILLISECONDS)
        }
        check(started.await(EDGE_WAIT_MS, TimeUnit.MILLISECONDS)) { "main did not start the blocker" }
        return { release.countDown() }
    }

    fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(EDGE_WAIT_MS)
        while (!condition() && System.nanoTime() < until) Thread.sleep(EDGE_POLL_MS)
        check(condition()) { "timed out: $what" }
    }

    /** Lets everything queued on "main" run. */
    fun settle() {
        mainExecutor.submit {}.get(EDGE_WAIT_MS, TimeUnit.MILLISECONDS)
        Thread.sleep(EDGE_SETTLE_MS)
        mainExecutor.submit {}.get(EDGE_WAIT_MS, TimeUnit.MILLISECONDS)
    }

    fun close() {
        scope.cancel()
        mainExecutor.shutdownNow()
    }
}
