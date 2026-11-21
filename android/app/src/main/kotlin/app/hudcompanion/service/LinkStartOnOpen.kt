// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context
import app.hudcompanion.enroll.EnrolStarter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** What one app open did to the link (T1.374): one value per rule of [LinkStartOnOpen]. */
internal enum class OpenStart { WISH_OFF, RUNNING, NOT_USABLE, STARTED, REFUSED }

/**
 * T1.374 (R1, matrix E41, E42, E106; C-S2-11): a visible screen starts the link by itself when the user wants it and
 * its service does not run. After a force stop, an APK update or a refused sticky restart nothing else brings the
 * service back. Wish off: nothing starts and no store is read (INV-5). Not enrolled, revoked, or an identity store
 * that cannot be read: nothing starts (R1-3). A running link is left alone: no `retryNow()` here, so the open path
 * never touches a live connection's status. The wish is only read, never written (the Settings switch and a
 * successful enrolment write it). Called from the visible activity only ([onVisible]), never from a broadcast or
 * another app (R1-5).
 */
internal class LinkStartOnOpen(
    private val wish: LinkWishStore,
    private val identity: () -> EnrolStarter,
    private val running: () -> Boolean,
    private val start: () -> Boolean,
) {
    /** Blocks (reads the identity stores): call it off the main thread. */
    fun run(): OpenStart =
        when {
            !wish.wanted -> OpenStart.WISH_OFF
            running() -> OpenStart.RUNNING
            !usable() -> OpenStart.NOT_USABLE
            start() -> OpenStart.STARTED
            else -> OpenStart.REFUSED
        }

    private fun usable(): Boolean = runCatching { identity().run { enrolled() && !revoked() } }.getOrDefault(false)

    companion object {
        /** One thread for the store reads of every open, ended when idle. */
        private val reads =
            ThreadPoolExecutor(1, 1, IDLE_S, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
                allowCoreThreadTimeOut(true)
            }
        private const val IDLE_S = 30L

        /**
         * The visible screen's `onResume`: checks the rules off the main thread and starts the service from the
         * foreground (allowed while the screen shows). A start the platform refuses leaves Home at "Link: stopped".
         */
        fun onVisible(context: Context) {
            val app = context.applicationContext
            val open =
                LinkStartOnOpen(LinkWish(app), { EnrolStarter.of(app) }, { LinkService.linkRunning }) {
                    LinkService.startIfWished(app)
                }
            reads.execute { open.run() }
        }
    }
}
