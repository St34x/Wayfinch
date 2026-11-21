// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import app.hudcompanion.hermeslink.link.HermesLink
import app.hudcompanion.hermeslink.link.WeatherAnswer
import app.hudcompanion.protocol.generated.WeatherCurrentBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * [WeatherSource] over our server (WEATHER-PHONE): one `weather.request` {lat, lon} of the [CoarsePoint] on the link's
 * weather lane; the answer is mapped by [replyOf] and handed back on the main thread. [link] is read off the main
 * thread (the link entry refuses the main thread); no link: `offline`. The phone never contacts a third party.
 */
internal class LinkWeatherSource(
    private val link: () -> HermesLink?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : WeatherSource {
    override fun request(
        point: CoarsePoint,
        reply: (WeatherReply) -> Unit,
    ) {
        scope.launch {
            val back = { answer: WeatherReply -> scope.launch(Dispatchers.Main) { reply(answer) } }
            val lane = runCatching { link() }.getOrNull()?.weather
            if (lane == null) {
                back(WeatherReply.Unavailable(OFFLINE))
            } else {
                lane.request(point.lat, point.lon) { back(replyOf(it)) }
            }
        }
    }

    companion object {
        private const val OFFLINE = "offline"
        private const val INVALID = "invalid"

        /** The server's answer in the app's terms; a `fetched_at` that is no sane instant is `invalid`. */
        fun replyOf(
            answer: WeatherAnswer,
            nowSeconds: Long = Instant.now().epochSecond,
        ): WeatherReply =
            when (answer) {
                is WeatherAnswer.Current -> current(answer.body, nowSeconds) ?: WeatherReply.Unavailable(INVALID)
                is WeatherAnswer.Unavailable -> WeatherReply.Unavailable(answer.reason)
            }

        /**
         * A `fetched_at` before [MIN_FETCHED_S] (2020-01-01) or more than [MAX_AHEAD_S] (a day) after [nowSeconds]
         * is no time of ours: the answer is refused here, so a negative or far time never reaches the glasses (I-3).
         */
        private fun current(
            body: WeatherCurrentBody,
            nowSeconds: Long,
        ): WeatherReply.Current? {
            val at = runCatching { Instant.parse(body.fetched_at).epochSecond }.getOrNull()
            val inRange = at != null && at >= MIN_FETCHED_S && at <= nowSeconds + MAX_AHEAD_S
            return if (at != null && inRange) {
                WeatherReply.Current(body.temp_c, body.wmo_code.toInt(), body.is_day, body.min_c, body.max_c, at)
            } else {
                null
            }
        }

        /** 2020-01-01T00:00:00Z in epoch seconds: no weather answer is older than this app. */
        const val MIN_FETCHED_S = 1_577_836_800L

        /** One day: the phone's clock may run behind the server's a little, not by more. */
        const val MAX_AHEAD_S = 86_400L
    }
}
