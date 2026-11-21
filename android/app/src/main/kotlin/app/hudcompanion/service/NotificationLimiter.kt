// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

/**
 * Decides when the link notification is posted again (T1.345, design 8.3): never for an unchanged text; a change of
 * the link state ([offer]'s `linkNow`: connected / not connected, and spec B-22 the glasses link state) at once; any
 * other change (a battery value) at most once per [MIN_GAP_MS], the newest value held and posted when the minute
 * ends. Runs on one thread (the service's main looper); [timer] is the same one-shot timer type as the glasses
 * policy's, so a fake clock tests it.
 */
internal class NotificationLimiter(
    private val clock: () -> Long,
    private val timer: ReconnectTimer,
    private val post: (String) -> Unit,
) {
    private var posted: String? = null
    private var postedAt = 0L
    private var link: Any? = null
    private var held: String? = null
    private var cancelHold: (() -> Unit)? = null

    /** The notification was shown by `startForeground` with [text]: nothing to post for it. */
    fun shown(
        text: String,
        linkNow: Any,
    ) = record(text, linkNow)

    fun offer(
        text: String,
        linkNow: Any,
    ) {
        val wait = postedAt + MIN_GAP_MS - clock()
        when {
            linkNow != link -> send(text, linkNow)
            text == posted -> drop()
            wait <= 0 -> send(text, linkNow)
            else -> hold(text, wait)
        }
    }

    /** The service ends: no held post may outlive its notification. */
    fun cancel() = drop().also { posted = null }

    private fun send(
        text: String,
        linkNow: Any?,
    ) {
        post(text)
        record(text, linkNow)
    }

    private fun record(
        text: String,
        linkNow: Any?,
    ) {
        drop()
        posted = text
        postedAt = clock()
        link = linkNow
    }

    private fun hold(
        text: String,
        wait: Long,
    ) {
        held = text
        if (cancelHold != null) return // the minute's end is already armed: the newest value wins
        cancelHold =
            timer.after(wait) {
                cancelHold = null
                held?.let { send(it, link) }
            }
    }

    private fun drop() {
        cancelHold?.invoke()
        cancelHold = null
        held = null
    }

    private companion object {
        const val MIN_GAP_MS = 60_000L
    }
}
