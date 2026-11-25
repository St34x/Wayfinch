// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.service.CountingTimer
import app.hudcompanion.service.GlassesReconnect
import app.hudcompanion.service.MemoryWish
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** One "process" of the glasses side: the reconnect policy over a stored wish, a counting timer, fake adapters. */
internal class GlassesProcess(
    val wish: MemoryWish,
    scope: CoroutineScope,
) {
    val timer = CountingTimer()
    val adapters = mutableListOf<FakeGlassesText>()
    private val holder = arrayOfNulls<ProtoGlasses>(1)
    val glasses: ProtoGlasses

    init {
        val policy = GlassesReconnect({ timer.now }, timer, wish) { checkNotNull(holder[0]).attempt() }
        glasses = ProtoGlasses({ FakeGlassesText { timer.now }.also { adapters += it } }, scope, policy)
        holder[0] = glasses
    }

    fun connects() = adapters.sumOf { a -> a.calls.count { it.kind == FakeGlassesText.Kind.CONNECT } }

    fun live() = adapters.last()

    fun controller() =
        ProtoController(
            FakeProtoLink(),
            glasses,
            ProtoDispatchers(Dispatchers.Unconfined, Dispatchers.Unconfined),
        ).also { it.replyPage = { true } } // the forget path counts the drawn answer: the page switch on
}
