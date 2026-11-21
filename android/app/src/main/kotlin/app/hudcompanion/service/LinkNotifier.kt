// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Keeps the shown link notification current (T1.345): listens to [LinkBattery] and posts the new text through
 * [NotificationLimiter] on the main looper, only while [linkShown] says the link notification is the foreground one (a
 * post after the stop would leave a loose copy). The owner is the one [LinkService] instance.
 */
internal class LinkNotifier(
    private val context: Context,
    private val linkShown: () -> Boolean,
) {
    private val main = Handler(Looper.getMainLooper())
    private val limiter = NotificationLimiter(SystemClock::elapsedRealtime, ::after) { repost() }

    init {
        LinkBattery.listen(this) { main.post(::changed) }
    }

    /** `startForeground` showed the notification with the current reading: nothing to post for it. */
    fun shown() = LinkBattery.reading.let { limiter.shown(it.text(context), it.linkState) }

    /** The service ends: no held post may outlive its notification, and the listener goes. */
    fun cancel() = limiter.cancel()

    fun release() = LinkBattery.release(this)

    private fun after(
        delayMs: Long,
        run: () -> Unit,
    ): () -> Unit {
        val task = Runnable(run)
        main.postDelayed(task, delayMs)
        return { main.removeCallbacks(task) }
    }

    private fun changed() {
        val now = LinkBattery.reading
        if (linkShown()) limiter.offer(now.text(context), now.linkState)
    }

    private fun repost() {
        if (!linkShown()) return
        val note = LinkService.linkNotification(context, LinkBattery.reading)
        context.getSystemService(NotificationManager::class.java).notify(LinkService.NOTIFICATION_ID, note)
    }
}
