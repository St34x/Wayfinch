// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import app.hudcompanion.R
import app.hudcompanion.enroll.AttemptKeeper
import app.hudcompanion.enroll.EnrolHolder
import app.hudcompanion.enroll.EnrolStarter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The app's one foreground service (M45c, T1.343): type `connectedDevice` only, not exported, no intent filter, the
 * app's own process (SAT-PL-80). It owns the link: the variant's [LinkSession] (the server link and the glasses
 * adapter) runs while the user wants it ([LinkWish]), so Home or a finished screen does not end it; it also holds the
 * process while an enrolment attempt ([EnrolHolder]) waits for the signer's answer. Starts: a visible screen
 * ([startLink], [keeper]) and, T1.374, the app's visible screen when the wish is on and no link runs
 * ([startIfWished], [LinkStartOnOpen]); while the session runs a returned network asks it for one attempt now
 * ([NetworkTrigger]). The system's restart after a kill (`START_STICKY`, a null intent) goes foreground only
 * while the link is wanted, and a refused foreground state stops it cleanly. `Stop` ([stop], from the app; the
 * notification has no action) clears the wish and closes the link. The wish is written when Start or Stop is asked
 * and every command only reads it, and one process-wide worker runs every open and close in order: the last request
 * wins however the platform orders or delays the commands (F1'). It stops when nothing runs (also when the session
 * ended: revoked, no enrolled link), never while a newer start is queued. It never starts an activity. Its ring log
 * is four numeric events (T1.377b, [ServiceLog]): the service started or stopped, the server link came up or
 * dropped; no host, device id, token or text. T1.450 (spec B-25): while it runs, [PhoneStateReceiver] adds one
 * `phone_state` / `bt_state` line per screen, idle, power-save or adapter broadcast to the drop log file. Its
 * notification never shows message text, host, device id or account (SAT-PL-81); its text is the glasses link state
 * while the glasses are wanted (spec B-22, [linkText]).
 */
@Suppress("TooManyFunctions") // reason: Android Service callbacks plus the link and glasses holds (T1.450)
class LinkService : Service() {
    private val main = Handler(Looper.getMainLooper())

    /** T1.374 R1-4: a returned network asks the running session for one attempt now, on the session worker. */
    private val network by lazy {
        NetworkTrigger(this, main) { session?.let { open -> worker.execute { open.retryNow() } } }
    }

    /** The open session; every change keeps [linkRunning] and the network watch in step (main thread only). */
    private var session: LinkSession? = null
        set(value) {
            field = value
            linkRunning = value != null
            if (value != null) network.watch() else network.unwatch()
        }
    private var enrolWaiting = false

    /** T1.377b: the ring lines of this service (kind and number only), written on the session worker. */
    private val ringLog by lazy { ServiceLog(RingEvents.sink(applicationContext), later = worker::execute) }

    /** T1.377b: `SERVICE_START` is written once per instance, with the first command. */
    private var startLogged = false

    /** T1.377b: why the service ends; [StopCode.SYSTEM] until [settle] stops it, [cause] (if any) says why. */
    private var stopCode = StopCode.SYSTEM
    private var cause: StopCode? = null

    /** The notification up now; `startForeground` runs again only when it changes. */
    private var shown: Shown? = null

    /** The newest start handled: [settle] stops the service only when no newer start is queued (`stopSelfResult`). */
    private var lastStart = 0

    /** T1.345: keeps the shown notification current (the limiter: never unchanged, battery <= 1/min). */
    private val notifier = LinkNotifier(this) { shown == Shown.LINK }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Spec B-25: the phone-state broadcasts go to the drop log while this service runs. */
    private var phoneWatch: AutoCloseable? = null

    override fun onCreate() {
        super.onCreate()
        live = this
        val app = applicationContext
        val receiver = PhoneStateReceiver(PhoneFacts::now, { DropLog.appendLine(app, it) }, GlassesOwner::bluetoothOn)
        phoneWatch = runCatching { receiver.listen(app) }.getOrNull()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        lastStart = startId
        val action = intent?.action
        if (!startLogged) {
            startLogged = true
            ringLog.serviceStart(startCodeOf(intent != null, action))
        }
        if (action == ACTION_STOP) cause = StopCode.STOP
        val opening = take(action)
        // a start by startForegroundService (all but Stop and the system's restart, whose intent is null) owes one
        // startForeground even when nothing will run, or the platform ends the process
        val owed = intent != null && action != ACTION_STOP
        val shows = (opening == null && !owed) || foreground(opening != null || session != null, action)
        if (shows) {
            opening?.let(::open)
            settle()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (live === this) live = null
        runCatching { phoneWatch?.close() }
        phoneWatch = null
        notifier.cancel()
        notifier.release()
        session?.let { open -> worker.execute { open.close() } }
        session = null
        ringLog.serviceStop(stopCode)
        super.onDestroy()
    }

    /** Handles the action; returns the session to open: the link is wanted, none runs, and no enrol start. */
    private fun take(action: String?): LinkSession? {
        if (action == ACTION_ENROL) holdEnrol()
        holdGlasses(action)
        // the wish was written when Start or Stop was asked ([startLink], [stop]): every command reads the newest one,
        // so a command the platform delivers late can never undo a later request (the last request wins)
        val wanted = LinkWish(this).wanted
        if (!wanted) closeLink()
        val linkStart = action == ACTION_LINK || action == null
        return if (linkStart && session == null && wanted) LinkSessions.of(applicationContext) else null
    }

    /** T1.450: the glasses actions; a system restart (no action) holds the glasses when the user wants them. */
    private fun holdGlasses(action: String?) {
        when (action) {
            ACTION_GLASSES -> glassesHeld = true
            ACTION_GLASSES_OFF -> glassesHeld = false
            null -> glassesHeld = GlassesWish(this).wanted
        }
    }

    private fun holdEnrol() {
        val run = EnrolHolder.current() ?: return
        enrolWaiting = true
        cause = null
        run.whenEnded {
            main.post {
                enrolWaiting = false
                // T1.345: a stored enrolment turns the link on (the wish is set; the switch only turns it off again)
                if (linkOnAfterEnrol(run.state, LinkWish(this)) && session == null) {
                    LinkSessions.of(applicationContext)?.let(::open)
                }
                settle()
            }
        }
    }

    private fun open(opened: LinkSession) {
        cause = null
        session = opened
        opened.watchLink { ringLog.link(it) }
        worker.execute { opened.open { main.post { ended(opened) } } }
    }

    private fun closeLink() {
        session?.let { open -> worker.execute { open.close() } }
        session = null
    }

    /**
     * The session cannot run any more (revoked, no enrolled link): it is closed and the service stops when idle. A
     * revoked session also clears the wish (T1.371, T1.345-4): no sticky restart, boot or presence trigger reopens
     * the link with the dead identity, and the Settings switch shows off; a new enrolment sets the wish again. A
     * session that ended without seeing the revocation (a process death right after it: the next start finds only the
     * stored revoked flag, SEC I2) clears the wish too, once the worker has read that flag.
     */
    private fun ended(which: LinkSession) {
        if (session !== which) return
        cause = StopCode.ENDED
        session = null
        if (which.revoked) LinkWish(this).wanted = false
        worker.execute {
            which.close()
            // SEC I2: read off the main thread; a read that throws counts as not revoked
            val stored = !which.revoked && runCatching { EnrolStarter.of(this).revoked() }.getOrDefault(false)
            if (stored) LinkWish(this).wanted = false
        }
        settle()
    }

    /** One notification for whatever runs; the service stops when nothing does. */
    private fun settle() {
        if (session == null && !enrolWaiting && !glassesHeld) {
            notifier.cancel()
            stopForeground(STOP_FOREGROUND_REMOVE)
            shown?.let { fgsLine(FgsState.OFF, it == Shown.WAITING) }
            shown = null
            stopCode = cause ?: StopCode.IDLE
            stopSelfResult(lastStart)
        } else {
            foreground(session != null, null)
        }
    }

    /**
     * Shows the notification of what runs, by `startForeground` only when it changes (no notify: T1.345). A refusal
     * (ForegroundServiceStartNotAllowedException in the background) stops everything, keeps the wish.
     */
    private fun foreground(
        linkRuns: Boolean,
        action: String?,
    ): Boolean {
        val kind = if (!linkRuns && (enrolWaiting || action == ACTION_ENROL)) Shown.WAITING else Shown.LINK
        if (kind == shown) return true
        val done = startNote(kind)
        fgsLine(FgsState.of(done), kind == Shown.WAITING)
        if (done) {
            shown = kind
            if (kind == Shown.LINK) notifier.shown()
            LinkChannel.retire(this) // NOTIF-1: the legacy channel goes once the notification sits on the new one
        } else {
            cause = StopCode.REFUSED
            session?.let { open -> worker.execute { open.close() } }
            session = null
            enrolWaiting = false
            settle()
        }
        return done
    }

    private enum class Shown { LINK, WAITING }

    /** `startForeground` with the notification of [kind]; false when the platform refused. Main thread only. */
    private fun startNote(kind: Shown): Boolean {
        val note = if (kind == Shown.LINK) linkNotification(this, LinkBattery.reading) else waitingNotification(this)
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val held = !LinkSessions.refuseForeground // a debug test hook; never set in release
        return held && runCatching { startForeground(NOTIFICATION_ID, note, type) }.isSuccess
    }

    /** NOTIF-1: the badge setting changed: re-show the notification on the new channel, then delete the old one. */
    private fun moveChannel() {
        shown?.let(::startNote)
        LinkChannel.retire(this)
    }

    /** Spec B-22: one `fgs_state` line in the drop log per foreground change (on, refused, off). */
    private fun fgsLine(
        state: FgsState,
        waiting: Boolean,
    ) = DropLog.appendLine(applicationContext, PhoneLine.fgs(PhoneClock.now(), state, waiting))

    internal companion object {
        const val ACTION_ENROL = "app.hudcompanion.service.ENROL"
        const val ACTION_LINK = "app.hudcompanion.service.LINK"
        const val ACTION_STOP = "app.hudcompanion.service.STOP"

        /** T1.450: the glasses are wanted (any Connect) / not any more (Disconnect, Forget): the service holds them. */
        const val ACTION_GLASSES = "app.hudcompanion.service.GLASSES"
        const val ACTION_GLASSES_OFF = "app.hudcompanion.service.GLASSES_OFF"

        /** T1.450: the service runs for the glasses link (drop log reads it). */
        @Volatile
        var glassesHeld = false
            private set

        /** T1.450: start (on) or release (off) the foreground service for the glasses link; false when refused. */
        fun holdForGlasses(
            context: Context,
            on: Boolean,
        ): Boolean {
            if (on) return start(context, ACTION_GLASSES)
            val app = context.applicationContext
            val intent = Intent(app, LinkService::class.java).setAction(ACTION_GLASSES_OFF)
            return runCatching { app.startService(intent) }.getOrNull() != null
        }

        const val NOTIFICATION_ID = 1

        /** The running instance (set in `onCreate`, cleared in `onDestroy`); only [badgeChanged] reads it. */
        @Volatile
        private var live: LinkService? = null

        /** NOTIF-1: badge setting written: a running service moves its notification ([moveChannel]), else retire. */
        fun badgeChanged(context: Context) {
            val running = live
            if (running == null) LinkChannel.retire(context) else running.main.post { running.moveChannel() }
        }

        /**
         * The process's one session worker: every `open`/`close` of every service instance runs here in order, so a
         * close queued by a going instance cannot overtake the next one's open. Its thread ends when idle.
         */
        private val worker =
            ThreadPoolExecutor(1, 1, IDLE_S, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
                allowCoreThreadTimeOut(true)
            }
        private const val IDLE_S = 30L

        /** T1.377b: the `SERVICE_START` code of the first command: the system's restart has no intent. */
        private fun startCodeOf(
            hasIntent: Boolean,
            action: String?,
        ): StartCode =
            when {
                !hasIntent -> StartCode.RESTART
                action == ACTION_ENROL -> StartCode.ENROL
                action == ACTION_STOP -> StartCode.STOP
                else -> StartCode.LINK
            }

        /** T1.374: a link session is open in this process (false after a kill, an update or a force stop). */
        @Volatile
        var linkRunning = false
            private set

        /**
         * T1.374 (R1): the visible screen's start of a link the user already wants ([LinkStartOnOpen]); the wish is
         * read, never written, so a Link-off stays off. False when the wish is off or the platform refused the start.
         */
        fun startIfWished(context: Context): Boolean = LinkWish(context).wanted && start(context, ACTION_LINK)

        /**
         * A visible screen wants the link (a start from the foreground); false when the platform refused it. The wish
         * is written here, when it is asked, so the last of [startLink] and [stop] wins whatever order the platform
         * delivers the commands in.
         */
        fun startLink(context: Context): Boolean {
            val wish = LinkWish(context)
            val before = wish.wanted
            wish.wanted = true
            return start(context, ACTION_LINK).also { if (!it) wish.wanted = before }
        }

        /** The app's `Stop` (the in-app switch, T1.345): clears the wish now, closes the link; false when refused. */
        fun stop(context: Context): Boolean {
            val app = context.applicationContext
            LinkWish(app).wanted = false
            val intent = Intent(app, LinkService::class.java).setAction(ACTION_STOP)
            return runCatching { app.startService(intent) }.getOrNull() != null
        }

        /**
         * The keeper the enrolment screen hands to [EnrolHolder.start]: starts this service from the visible screen
         * (always allowed); false when the platform refused it, and the attempt then sends nothing.
         */
        fun keeper(context: Context): AttemptKeeper = AttemptKeeper { start(context, ACTION_ENROL) }

        private fun start(
            context: Context,
            action: String,
        ): Boolean {
            val app = context.applicationContext
            val intent = Intent(app, LinkService::class.java).setAction(action)
            return runCatching { app.startForegroundService(intent) }.getOrNull() != null
        }

        /**
         * The fixed "Waiting for confirmation" notification (SAT-PL-81): one title from a resource, no text, no host,
         * code, fingerprint or device id, no action and no `PendingIntent`, public on the lock screen.
         */
        fun waitingNotification(context: Context): Notification =
            base(context).setContentTitle(context.getString(R.string.app_link_waiting)).build()

        /**
         * The link notification (T1.343, T1.345; operator 2026-11-02: like the vendor app, no buttons, `Stop` lives in
         * the app): the app name, the text from [linkText] (spec B-22: the glasses link state while the glasses are
         * wanted, the battery levels; only an enum and `Int?` values, no other text can reach it), a tap opens the
         * launcher screen by an explicit immutable intent, no action; never message text, host, device id or account
         * (SAT-PL-81).
         */
        fun linkNotification(
            context: Context,
            reading: LinkBattery.Reading,
        ): Notification {
            val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            return base(context)
                .setContentTitle(context.applicationInfo.loadLabel(context.packageManager))
                .setContentText(linkText(LinkFormats.of(context), reading))
                .setContentIntent(launch?.let { PendingIntent.getActivity(context, 0, it, immutable) })
                .build()
        }

        private fun base(context: Context): Notification.Builder =
            Notification
                .Builder(context, LinkChannel.ensure(context))
                .setSmallIcon(R.drawable.ic_stat_wayfinch)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setOnlyAlertOnce(true) // NOTIF-1: a text update never alerts again (pattern: Faceclaw)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }
}
