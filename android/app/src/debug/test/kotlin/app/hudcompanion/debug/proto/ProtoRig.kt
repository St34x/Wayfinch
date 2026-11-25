// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.conversation.ConversationEntry
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesText
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal const val MAIN_THREAD = "fake-main"
private const val WAIT_MS = 5_000L
private const val POLL_MS = 5L

/** A [ProtoLink] the test drives: [attempts] is every `send` call, [sent] the ones a welcomed link took. */
internal class FakeProtoLink : ProtoLink {
    val status = MutableStateFlow(LinkStatus())
    val inbound = Channel<MsgOutBody>(Channel.UNLIMITED)
    val lanes = Channel<LaneRefusal>(Channel.UNLIMITED)
    val attempts = CopyOnWriteArrayList<String>()
    val sent = CopyOnWriteArrayList<String>()
    val startThreads = CopyOnWriteArrayList<String>()
    private val ids = AtomicInteger()

    override val state: StateFlow<LinkStatus> = status
    override val messages: Flow<MsgOutBody> = inbound.receiveAsFlow()
    override val refusals: Flow<LaneRefusal> = lanes.receiveAsFlow()

    val stops = AtomicInteger()

    /** T1.374: every `retryNow()` the controller passed on. */
    val retries = AtomicInteger()

    override fun retryNow(): Boolean = retries.incrementAndGet() > 0

    override fun start() {
        startThreads += Thread.currentThread().name.substringBefore(" @")
    }

    override fun stop() {
        stops.incrementAndGet()
    }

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

/** A [GlassesText] over [FakeGlassesText] that also records the calling thread and the order across adapters. */
internal class RecordingGlasses(
    val name: String,
    val inner: FakeGlassesText,
    private val events: MutableList<String>,
) : GlassesText by inner {
    val threads = CopyOnWriteArrayList<String>()
    val entriesAtShow = CopyOnWriteArrayList<List<ConversationEntry>>()
    var peek: () -> List<ConversationEntry> = { emptyList() }
    var forgetResult = true

    private fun note(what: String) {
        threads += Thread.currentThread().name.substringBefore(" @")
        events += "$name:$what"
    }

    override fun connect() = inner.connect().also { note("connect") }

    override fun showText(text: String) =
        inner.showText(text).also {
            note("showText")
            entriesAtShow += peek()
        }

    override fun clear() = inner.clear().also { note("clear") }

    override fun release() = inner.release().also { note("release") }

    override fun forget(): Boolean = inner.forget().also { note("forget") }.and(forgetResult)
}

/** The text of the newest answer (the single-string view the T1.245 tests were written against). */
internal val ProtoUi.answer: String get() = entries.lastOrNull { !it.asked }?.text.orEmpty()

/** The controller over fakes, on a one-thread "main" named [MAIN_THREAD] and a separate worker thread. */
internal class ProtoRig {
    val link = FakeProtoLink()
    val events = CopyOnWriteArrayList<String>()
    val adapters = CopyOnWriteArrayList<RecordingGlasses>()
    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, MAIN_THREAD) }
    private val workerExecutor = Executors.newSingleThreadExecutor { Thread(it, "fake-worker") }
    val main: CoroutineDispatcher = mainExecutor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    val glasses =
        ProtoGlasses(
            {
                RecordingGlasses("g${adapters.size}", FakeGlassesText(), events).also {
                    it.peek = { controller.ui.value.entries }
                    events += "build:${it.name}"
                    adapters += it
                }
            },
            scope,
        )
    val controller: ProtoController =
        ProtoController(link, glasses, ProtoDispatchers(main, workerExecutor.asCoroutineDispatcher()))
            .also { it.replyPage = { true } } // these tests draw every answer: the page switch on

    val fake: FakeGlassesText get() = adapters.last().inner

    fun shown(): List<String> =
        fake.calls
            .filter { it.kind == FakeGlassesText.Kind.SHOW_TEXT }
            .map { it.text.orEmpty() }

    fun linkUp() {
        link.status.value = LinkStatus(connected = true)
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
        workerExecutor.shutdownNow()
    }

    private companion object {
        const val SETTLE_MS = 50L
    }
}
