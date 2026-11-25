// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.protocol.codec.CodecResult
import app.hudcompanion.protocol.codec.encodeOutgoing
import app.hudcompanion.protocol.generated.AckBody
import app.hudcompanion.protocol.generated.Body
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.HelloBody
import app.hudcompanion.protocol.generated.HelloGlasses
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant

/** What the phone tells the server in its `hello`, besides `lastAckedSeq` (the [SeqFloor]). */
public class HelloInfo(
    public val appVersion: String,
    public val manifestHash: String,
    public val glasses: HelloGlasses,
)

/** One line of the link log: status and close codes, codec refusal names and fixed words only (SAT-PL-65). */
public fun interface SessionLog {
    public fun line(text: String)
}

/**
 * A clock for `LinkStates` that the wall clock cannot move (T1.24e security carry): [nanos] since an arbitrary
 * origin, as an [Instant]. Only differences between its readings mean anything.
 */
public fun monotonicClock(nanos: () -> Long = System::nanoTime): () -> Instant = { Instant.ofEpochSecond(0, nanos()) }

/**
 * Builds the device's frames: a fresh ULID `id`, `ts` from [clock], no `seq` (the device never numbers a frame).
 * [clock] is the wall clock of the frames only, the one wall-clock read under `link/session/`.
 */
internal class OutgoingFrames(
    private val clock: Clock = Clock.systemUTC(),
    private val random: SecureRandom = SecureRandom(),
) {
    fun hello(
        info: HelloInfo,
        lastAckedSeq: Long,
    ): CodecResult<String> = text(HelloBody(info.appVersion, PROTOCOL, lastAckedSeq, info.manifestHash, info.glasses))

    fun ack(upToSeq: Long): CodecResult<String> = text(AckBody(upToSeq))

    /**
     * The text of [body] with the envelope [id] and, for a `msg.in` to a chosen agent, its [lane] (null: the server's
     * home lane), through the T1.18a `encodeOutgoing` only: never an invalid frame.
     */
    fun text(
        body: Body,
        id: String = newId(),
        lane: String? = null,
    ): CodecResult<String> =
        encodeOutgoing(Envelope(v = VERSION, id = id, ts = clock.instant().toString(), lane = lane, body = body))

    /** A new envelope id: the `corr` a lane refusal names (T1.24h, item 10). */
    fun newId(): String = ulid()

    /** 48 bits of milliseconds then 80 random bits, Crockford base32 (the schema's `ulid`). */
    private fun ulid(): String {
        val chars = CharArray(ULID_CHARS)
        var time = clock.millis()
        for (at in TIME_CHARS - 1 downTo 0) {
            chars[at] = CROCKFORD[(time and LOW_FIVE_BITS).toInt()]
            time = time ushr BITS_PER_CHAR
        }
        for (at in TIME_CHARS until ULID_CHARS) chars[at] = CROCKFORD[random.nextInt(CROCKFORD.length)]
        return String(chars)
    }

    private companion object {
        const val VERSION = 1L

        /**
         * Protocol level 4: this phone reads `welcome.agents` and `msg.out.agent` (level 2), `reply.channel`, sends
         * `reply.channel.set` (level 3), reads `welcome.limits.maxUpload` and sends `msg.in.attachments` (level 4).
         */
        private const val PROTOCOL = 4L
        const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        const val ULID_CHARS = 26
        const val TIME_CHARS = 10
        const val BITS_PER_CHAR = 5
        const val LOW_FIVE_BITS = 31L
    }
}
