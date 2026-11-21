// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.text.KeepAliveWake
import app.hudcompanion.settings.PrefsSettingsStorage
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Base F2 #12: runs [run] once, at the first of two timers: [first] (a thread or coroutine timer: on time while the
 * CPU is awake, but on uptime, which stops while the phone sleeps) and [second] (a wake-up alarm, which fires in sleep
 * too); the other one is cancelled. While [on] says no (setting `link.keepalive_wake` off; a read that throws counts as
 * on, the default) only [first] is armed, as before this class.
 */
internal class FirstOfTimers(
    private val first: ReconnectTimer,
    private val second: ReconnectTimer,
    private val on: () -> Boolean,
) : ReconnectTimer {
    override fun after(
        delayMs: Long,
        run: () -> Unit,
    ): () -> Unit {
        if (!runCatching { on() }.getOrDefault(true)) return first.after(delayMs, run)
        val done = AtomicBoolean(false)
        val cancels = CopyOnWriteArrayList<() -> Unit>()
        val once = {
            if (done.compareAndSet(false, true)) {
                cancels.forEach { it() }
                run()
            }
        }
        cancels += first.after(delayMs, once)
        cancels += second.after(delayMs, once)
        if (done.get()) cancels.forEach { it() } // fired while arming: the timer armed after it goes too
        return { if (done.compareAndSet(false, true)) cancels.forEach { it() } }
    }
}

/**
 * A [ReconnectTimer] on `AlarmManager.setAndAllowWhileIdle(ELAPSED_REALTIME_WAKEUP)`: it wakes the CPU and is allowed
 * in Doze, and needs no exact-alarm permission (the app holds none; the platform may deliver it later than asked and
 * rations it in Doze). Its receiver is registered at run time, not exported; the `PendingIntent` is immutable, one-shot
 * and names our package. When it fires, a partial wake lock is held for [holdMs] (with that timeout) and [run] runs on
 * the main looper (the receiver's thread).
 */
internal class AlarmTimer(
    private val app: Context,
    private val holdMs: Long,
) : ReconnectTimer {
    override fun after(
        delayMs: Long,
        run: () -> Unit,
    ): () -> Unit {
        val alarms = app.getSystemService(AlarmManager::class.java) ?: return {}
        val id = nextId.incrementAndGet()
        val intent = Intent(action(app)).setPackage(app.packageName).putExtra(EXTRA_ID, id)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT
        val pending = PendingIntent.getBroadcast(app, id, intent, flags)
        install(app)
        due[id] = holdMs to run
        val at = SystemClock.elapsedRealtime() + delayMs
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pending)
        return {
            due.remove(id)
            alarms.cancel(pending)
        }
    }

    /** The one receiver of the process for every [AlarmTimer]: the due runs by id, each with its wake-lock hold. */
    private companion object {
        private const val EXTRA_ID = "id"
        private val nextId = AtomicInteger()
        private val due = ConcurrentHashMap<Int, Pair<Long, () -> Unit>>()
        private val installed = AtomicBoolean(false)
        private var lock: PowerManager.WakeLock? = null

        private val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    val (holdMs, run) = due.remove(intent.getIntExtra(EXTRA_ID, -1)) ?: return
                    hold(context.applicationContext, holdMs)
                    runCatching { run() }
                }
            }

        private fun action(app: Context): String = app.packageName + ".glasses.LINK_TIMER"

        private fun install(app: Context) {
            if (installed.compareAndSet(false, true)) {
                app.registerReceiver(receiver, IntentFilter(action(app)), Context.RECEIVER_NOT_EXPORTED)
            }
        }

        @Synchronized
        private fun hold(
            app: Context,
            holdMs: Long,
        ) {
            val current =
                lock ?: app
                    .getSystemService(PowerManager::class.java)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hudcompanion:glasses-link-timer")
                    ?.apply { setReferenceCounted(false) }
                    ?.also { lock = it }
                    ?: return
            current.acquire(holdMs) // a timeout: the lock goes by itself
        }
    }
}

/**
 * The link's timers that must also run while the phone sleeps (base F2 #12; the operator's 5336 log: keep-alive gaps of
 * 5-43 min for a 60 s timer): the driver's keep-alive and the reconnect policy's waits. Each is the first of its old
 * uptime timer and a wake-up [AlarmTimer], while the setting `link.keepalive_wake` is on (default).
 */
internal object LinkTimers {
    /** A retry or a connect-limit timer only starts a connect: the GATT callbacks wake the CPU from there on. */
    private const val RETRY_HOLD_MS = 1_000L

    private val thread: Handler by lazy { Handler(HandlerThread("glasses-keepalive").apply { start() }.looper) }

    private fun wakeOn(app: Context): Boolean =
        SettingsStore(PrefsSettingsStorage(app), SettingsLog {}).get(SettingKeys.LINK_KEEPALIVE_WAKE)

    /** Installs the keep-alive's timer in the driver (once per process, from the controller's build). */
    fun keepAlive(app: Context) {
        val onThread =
            ReconnectTimer { delayMs, run ->
                val work = Runnable(run)
                thread.postDelayed(work, delayMs)
                val cancel: () -> Unit = { thread.removeCallbacks(work) }
                cancel
            }
        val timer = FirstOfTimers(onThread, AlarmTimer(app, KeepAliveWake.HOLD_MS)) { wakeOn(app) }
        KeepAliveWake.install { delayMs, work -> timer.after(delayMs) { work.run() } }
    }

    /** The reconnect policy's timer: [ScopeTimer] on the main looper, plus the wake-up alarm. */
    fun retry(
        app: Context,
        scope: CoroutineScope,
    ): ReconnectTimer = FirstOfTimers(ScopeTimer(scope), AlarmTimer(app, RETRY_HOLD_MS)) { wakeOn(app) }
}
