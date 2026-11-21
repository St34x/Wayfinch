// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * T1.346: the boot and update receiver (manifest: `exported="false"`, a filter of the two [BootRestart.ACTIONS] only,
 * SAT-PL-80). It hands the action, and nothing else of the intent, to [BootRestart]: a foreign action returns at once
 * (no store read, no thread); one of the two system actions is checked off the main thread while the broadcast is
 * held open (`goAsync`), so the start runs inside the system's start window for a boot or update broadcast. It never
 * starts an activity and writes no log line.
 */
class BootRestartReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val action = intent.action
        if (action !in BootRestart.ACTIONS) return
        val app = context.applicationContext
        // null when called outside a delivered broadcast (a direct call in a test)
        val pending: PendingResult? = goAsync()
        reads.execute {
            try {
                BootRestart.of(app).run(action)
            } finally {
                pending?.finish()
            }
        }
    }

    private companion object {
        /** One thread for the store reads of every broadcast, ended when idle. */
        val reads =
            ThreadPoolExecutor(1, 1, IDLE_S, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
                allowCoreThreadTimeOut(true)
            }
        const val IDLE_S = 30L
    }
}
