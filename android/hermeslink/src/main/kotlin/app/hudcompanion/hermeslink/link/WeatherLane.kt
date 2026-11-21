// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.WeatherCurrentBody
import app.hudcompanion.protocol.generated.WeatherRequestBody
import app.hudcompanion.protocol.generated.WeatherUnavailableBody
import java.util.Locale

/** The answer to one [WeatherLane.request]; no case carries a place. */
public sealed interface WeatherAnswer {
    /** The server's `weather.current` for the request. */
    public data class Current(
        public val body: WeatherCurrentBody,
    ) : WeatherAnswer

    /**
     * No weather: [reason] is the server's `weather.unavailable` wire word (`upstream`, `invalid`, `disabled`, `rate`)
     * or the lane's own `offline` (no welcomed connection, or it ended while the request waited).
     */
    public data class Unavailable(
        public val reason: String,
    ) : WeatherAnswer
}

/**
 * The weather lane of the link (WEATHER-PHONE; protocol/README.md "Weather"): [request] sends one `weather.request`
 * with a new envelope id on the live connection; THE `weather.current` / `weather.unavailable` whose `corr` is that id
 * answers it, any other is dropped. One request waits at a time: a newer one takes the older one's place (the older
 * gets no answer). Nothing is queued or re-sent: no welcomed connection, or its end while the request waits, answers
 * `offline`. No timeout of its own: the caller's refresh tick asks again. Log lines are fixed words, never the place.
 */
public class WeatherLane internal constructor(
    private val ids: () -> String,
    private val send: (WeatherRequestBody, String) -> Boolean,
    private val log: SessionLog,
) {
    private class Waiting(
        val corr: String,
        val answer: (WeatherAnswer) -> Unit,
    )

    private val lock = Any()
    private var waiting: Waiting? = null

    /**
     * Asks the server for the weather at [lat], [lon] (the caller rounds both to 2 decimals); [answer] runs at most
     * once, on the link's thread or at once on the caller's (`offline`). Never blocks on the network.
     */
    public fun request(
        lat: Double,
        lon: Double,
        answer: (WeatherAnswer) -> Unit,
    ) {
        val mine = Waiting(ids(), answer)
        synchronized(lock) { waiting = mine }
        val sent = runCatching { send(WeatherRequestBody(lat, lon), mine.corr) }.getOrDefault(false)
        if (!sent && take(mine.corr) != null) {
            log.line("link: weather offline")
            answer(WeatherAnswer.Unavailable(OFFLINE))
        }
    }

    /** A `weather.current` or `weather.unavailable` of the live connection: the waiting request's if `corr` matches. */
    internal fun answer(frame: Envelope) {
        val result =
            when (val body = frame.body) {
                is WeatherCurrentBody -> WeatherAnswer.Current(body)
                is WeatherUnavailableBody -> WeatherAnswer.Unavailable(body.reason.name.lowercase(Locale.ROOT))
                else -> return
            }
        val wait = frame.corr?.let(::take)
        if (wait == null) {
            log.line("link: weather dropped")
        } else {
            wait.answer(result)
        }
    }

    /** The connection ended: the waiting request answers `offline`, never re-sent. */
    internal fun ended() {
        val wait = synchronized(lock) { waiting.also { waiting = null } }
        wait?.answer?.invoke(WeatherAnswer.Unavailable(OFFLINE))
    }

    private fun take(corr: String): Waiting? =
        synchronized(lock) { waiting?.takeIf { it.corr == corr }?.also { waiting = null } }

    private companion object {
        const val OFFLINE = "offline"
    }
}
