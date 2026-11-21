// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.DriverHooks
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The glasses mic as the native AI session sees it (T1.443): the driver's `DeviceManager.handleGlassesMicData` calls
 * [packet] for every LC3 packet. A packet is kept only while one collector of [packets] has armed the tap AND the
 * adapter still owns the driver hooks ([owns]) AND it comes from the arm that collector listens to ([MicArmPick],
 * T1.461: left first, right after [ARM_FALLBACK_MS] with no left packet, never both); every other packet is dropped on
 * the spot: counted in [dropped], never buffered, never logged. [accepted] counts only the audio that reached a
 * collector's buffer. T1.458: per arm, the counts with the drop reason, the driver's duplicate drops and (T1.461) the
 * raw trailer counters go to [log] as one counter line ([MicArmLog]).
 *
 * One collector at a time: a second collect while one is armed ends at once (it never takes the first one's audio).
 * The buffer holds [BUFFER] packets (1.28 s); a slow collector loses the oldest. Cancelling the collect disarms the
 * tap, [close] ends the collector and refuses every later one (adapter release). The emitted array is a copy.
 */
internal class MicTap(
    log: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val owns: () -> Boolean,
) : DriverHooks.MicSink {
    private val armed = AtomicReference<Channel<ByteArray>?>(null)
    private val pick = AtomicReference<MicArmPick?>(null)
    private val closed = AtomicBoolean(false)
    private val acceptedCount = AtomicLong()
    private val droppedCount = AtomicLong()
    private val arms = MicArmLog(log)

    /** Packets that reached a collector's buffer. */
    val accepted: Long get() = acceptedCount.get()

    /** Packets refused at the tap: nobody collecting, hooks not owned, closed, the other arm, or a bad size. */
    val dropped: Long get() = droppedCount.get()

    override fun packet(data: ByteArray): Unit = packet(data, DriverHooks.UNKNOWN_ARM)

    override fun packet(
        data: ByteArray,
        arm: String,
    ) {
        val target = armed.get()
        val why =
            when {
                target == null -> MicDrop.NO_COLLECTOR
                data.size !in 1..MAX_PACKET -> MicDrop.SIZE
                !owns() -> MicDrop.NOT_OWNER
                pick.get()?.takes(arm, clock()) == false -> MicDrop.OTHER_ARM
                !target.trySend(data.copyOf()).isSuccess -> MicDrop.CLOSED
                else -> null
            }
        (if (why == null) acceptedCount else droppedCount).incrementAndGet()
        if (why == null) arms.accepted(arm) else arms.dropped(arm, why)
    }

    override fun duplicate(arm: String) = arms.duplicate(arm)

    override fun raw(
        arm: String,
        counter: Int,
    ) = arms.raw(arm, counter)

    /** Arms the tap on collect (with a fresh arm choice) and disarms it when the collect ends, for whatever reason. */
    fun packets(): Flow<ByteArray> =
        flow {
            val own = Channel<ByteArray>(BUFFER, BufferOverflow.DROP_OLDEST)
            val choice = MicArmPick(ARM_FALLBACK_MS)
            if (closed.get() || !armed.compareAndSet(null, own)) return@flow
            pick.set(choice)
            try {
                if (closed.get()) return@flow // closed between the check and the arming
                for (packet in own) {
                    if (closed.get()) break // a closed tap hands over nothing more, whatever is still buffered
                    emit(packet)
                }
            } finally {
                pick.compareAndSet(choice, null)
                armed.compareAndSet(own, null)
                own.cancel()
            }
        }

    /** The adapter was released: the collector ends, later packets are dropped and a new collect ends at once. */
    fun close() {
        closed.set(true)
        armed.getAndSet(null)?.close()
    }

    companion object {
        /** What the driver hands over at most (`min(size, 200)`): 5 LC3 frames of 40 bytes. */
        const val MAX_PACKET = 200

        /** Packets held for a slow collector. */
        const val BUFFER = 64

        /** The right arm becomes the source after it sent this long with no left packet (open-g2-hub: 20 packets). */
        const val ARM_FALLBACK_MS = 1_000L
    }
}
