// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.glasses.port.NativeAiLink
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [NativeAiLink] for tests of its users: the real FrameGuard rows judge every [send] (so a frame the real link would
 * refuse is refused here too), accepted frames are recorded in [sent], events and mic packets are scripted with [emit]
 * and [mic], and the mic follows the same tap rules as the real link. [connected] false = every send is refused.
 */
public class FakeNativeAiLink : NativeAiLink {
    private val shared =
        MutableSharedFlow<NativeAiEvent>(extraBufferCapacity = BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val tap = MicTap { true }
    private val guard = FrameGuard()
    private val frames = CopyOnWriteArrayList<ByteArray>()

    @Volatile public var connected: Boolean = true

    /** The frames sent so far, oldest first (copies). */
    public val sent: List<ByteArray> get() = frames.toList()

    override val events: Flow<NativeAiEvent> = shared.asSharedFlow()
    override val micAccepted: Long get() = tap.accepted
    override val micDropped: Long get() = tap.dropped

    override fun send(payload: ByteArray): Boolean {
        val frame = payload.copyOf()
        val sends = connected && guard.decide(NativeAiRow.SERVICE, frame).allowed
        if (sends) frames += frame
        return sends
    }

    override fun micPackets(): Flow<ByteArray> = tap.packets()

    /** The glasses sent [event]. */
    public fun emit(event: NativeAiEvent) {
        shared.tryEmit(event)
    }

    /** The driver read one mic packet. */
    public fun mic(packet: ByteArray) {
        tap.packet(packet)
    }

    private companion object {
        const val BUFFER = 16
    }
}
