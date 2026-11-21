// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.content.Context
import app.hudcompanion.conversation.ChatEntry
import app.hudcompanion.hermeslink.enroll.EnrolEntry
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.hermeslink.identity.KeyAttempt
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.enroll.keyFingerprint
import app.hudcompanion.todo.TodoEntry
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * The one seam between the enrolment screen and `:hermeslink` (T1.23k). Every method blocks and runs off the main
 * thread; any of them may throw (the entry cannot be built before the first unlock or on a Keystore fault), and the
 * screen shows that as [EnrolScreenState.Failed] (before the tap) or [EnrolScreenState.AttemptFailed] (after it).
 */
internal interface EnrolStarter {
    /** The start-up marker check (T1.23h), once on create, before the tap is enabled (SEC T1.23n I-3). */
    fun startupCheck(): EnrolResult?

    /** True while an attempt's marker is on disk, the in-progress probe (SEC T1.23k0 I-5). */
    fun inProgress(): Boolean

    /**
     * "Enrolled or not" (T1.23m, `EnrolEntry.enrolled()`): true puts the re-enrol confirm before the tap sends. The
     * production starter always asks the entry; only a test starter may keep this default.
     */
    fun enrolled(): Boolean = false

    /**
     * The stored revoked flag (T1.371, SEC I2, `EnrolEntry.revoked()`): the link service clears the link wish on it.
     * Only a test starter may keep this default.
     */
    fun revoked(): Boolean = false

    /**
     * B3 (SEC-SPEC-05/06, `EnrolEntry.otherServer`): true when [parsed] names another server than the stored trust
     * record (origin OR pins). Only a test starter may keep this default.
     */
    @Suppress("UnusedParameter") // reason: the default of a test starter answers the same for every payload
    fun otherServer(parsed: EnrolmentPayload.Parsed): Boolean = false

    /**
     * Exactly one attempt for [parsed]: a fresh key, its T1.23c fingerprint to [keyShown] before anything is sent (the
     * waiting state, T1.23l), then the send with that same [parsed].
     */
    fun start(
        parsed: EnrolmentPayload.Parsed,
        keyShown: (String) -> Unit,
    ): EnrolResult

    companion object {
        /** Test hook only: set before the launch and reset after. Nothing in the intent can reach it. */
        @Volatile
        internal var testStarter: EnrolStarter? = null

        /** The starter of a screen: the test hook if set, else the [EnrolEntry] facade of the process. */
        fun of(context: Context): EnrolStarter = testStarter ?: EntryStarter(context.applicationContext)
    }
}

/**
 * M45c: keeps the process alive while an attempt waits (the app's foreground service, `service/LinkService`). Called
 * once per new attempt, on the main thread, before anything is sent; false (the platform refused the start) fails the
 * attempt unsent.
 */
internal fun interface AttemptKeeper {
    fun keep(): Boolean
}

/**
 * The production starter: calls only the [EnrolEntry] facade and builds no `:hermeslink` object itself. Every call
 * first builds the process's to-do entry ([TodoEntry.first], SEC-264b-B1) and chat entry ([ChatEntry.first]): their
 * wipe hooks are in step 5 before the facade's start re-run, and a still-set revoked flag wipes the list and the chat
 * before a new enrolment can clear the flag.
 */
private class EntryStarter(
    private val app: Context,
) : EnrolStarter {
    private fun entry(): EnrolEntry = TodoEntry.first(app) { ChatEntry.first(app) { EnrolEntry.get(app) } }

    override fun startupCheck(): EnrolResult? = entry().startupCheck()

    override fun inProgress(): Boolean = entry().hasPendingMarker()

    override fun enrolled(): Boolean = entry().enrolled()

    override fun revoked(): Boolean = entry().revoked()

    override fun otherServer(parsed: EnrolmentPayload.Parsed): Boolean = entry().otherServer(parsed)

    override fun start(
        parsed: EnrolmentPayload.Parsed,
        keyShown: (String) -> Unit,
    ): EnrolResult {
        val entry = entry()
        return when (val key = entry.newEnrolmentKey()) {
            is KeyAttempt.Created -> entry.run(parsed, key.key.also { keyShown(keyFingerprint(it.spkiDer())) })
            is KeyAttempt.Refused, is KeyAttempt.Failed -> EnrolResult.Failed
        }
    }
}

/**
 * The one attempt of the process (T1.23l): it lives here, not in a screen, so a recreated screen re-attaches to it
 * and a tap while it runs starts nothing new. Whether it ended (also by a cancellation) is read from its own
 * [EnrolRun.state], never from the worker's interrupt flag (T1.23e r2 follow-up 3).
 */
internal object EnrolHolder {
    private val work: ExecutorService = Executors.newSingleThreadExecutor()

    @Volatile
    private var held: EnrolRun? = null

    /** The payload [held] runs for; compared by value with a later tap's (SAT-PL-49). */
    private var heldFor: EnrolmentPayload.Parsed? = null

    /** The attempt a recreated screen re-attaches to: running, or ended and not yet left by its screen. */
    fun current(): EnrolRun? = held

    /**
     * M45c: the attempt a NEW screen (no saved state, e.g. opened again from the launcher after Home) attaches to: the
     * held one for a screen without a link (the paste input), else only one held for a payload equal to [parsed]; a
     * screen for another link keeps its own confirm and its tap then shows "already in progress" (SAT-PL-49).
     */
    @Synchronized
    fun forNewScreen(
        hasLink: Boolean,
        parsed: EnrolmentPayload.Parsed?,
    ): EnrolRun? = held?.takeIf { !hasLink || (parsed != null && heldFor == parsed) }

    /**
     * A new attempt for [parsed] on the process worker; the running attempt if it runs for an equal payload (the same
     * link opened again); null while an attempt for another payload runs (SAT-PL-49, "already in progress"; REV and
     * SEC I-1 of T1.23l): the tap sends nothing and attaches to nothing. M45c: [keeper] starts the foreground service
     * that holds the process while the attempt waits; when it refuses, the attempt fails before anything is sent.
     */
    @Synchronized
    fun start(
        starter: EnrolStarter,
        parsed: EnrolmentPayload.Parsed,
        keeper: AttemptKeeper,
    ): EnrolRun? {
        held?.takeIf { it.state is EnrolScreenState.Waiting }?.let { return it.takeIf { heldFor == parsed } }
        val run = EnrolRun()
        held = run
        heldFor = parsed
        if (keeper.keep()) work.submit { run.execute(starter, parsed) } else run.refused()
        return run
    }

    /** Forgets [run] once it ended and its screen leaves; a running attempt stays held. */
    @Synchronized
    fun release(run: EnrolRun) {
        if (held === run && run.state !is EnrolScreenState.Waiting) {
            held = null
            heldFor = null
        }
    }
}

/** One attempt and the one screen that shows it; [state] is [EnrolScreenState.Waiting] until the attempt ended. */
internal class EnrolRun {
    /** A number of this process (from 1), the only thing a screen keeps in its saved state. */
    val id: Int = ids.incrementAndGet()

    @Volatile
    var state: EnrolScreenState = EnrolScreenState.Waiting(null)
        private set

    /**
     * SAT-PL-48 (T1.23n, B-1): the pasted text of this attempt, in memory only (never saved, logged or shown), until a
     * focused screen of the ended attempt ran the clip clear; a recreated screen finds it here.
     */
    @Volatile
    var pasted: String? = null

    /** T1.345: the notification ask was made on this attempt's success screen (a new screen must not repeat it). */
    @Volatile
    var notificationAsked = false

    @Volatile
    private var fingerprint = ""

    @Volatile
    private var screen: ((EnrolScreenState) -> Unit)? = null

    /** What runs once the attempt ended (M45c: the foreground service stops); guarded by itself. */
    private val ends = mutableListOf<() -> Unit>()

    /** Runs [action] once this attempt ended: at once if it already has, else right after its result is posted. */
    fun whenEnded(action: () -> Unit) {
        val now = synchronized(ends) { (state !is EnrolScreenState.Waiting).also { if (!it) ends += action } }
        if (now) action()
    }

    /** M45c: the foreground service could not be started, so nothing was sent: the attempt failed. */
    fun refused() = post(EnrolScreenState.AttemptFailed)

    fun attach(show: (EnrolScreenState) -> Unit) {
        screen = show
        show(state)
    }

    fun detach(show: (EnrolScreenState) -> Unit) {
        if (screen === show) screen = null
    }

    /** Catch rule: anything thrown ends in [EnrolScreenState.AttemptFailed]; no message is kept, shown or logged. */
    @Suppress("TooGenericExceptionCaught", "InstanceOfCheckForException", "SwallowedException") // reason: fails closed
    fun execute(
        starter: EnrolStarter,
        parsed: EnrolmentPayload.Parsed,
    ) {
        try {
            val result =
                starter.start(parsed) { shown ->
                    fingerprint = shown
                    post(EnrolScreenState.Waiting(shown))
                }
            post(ended(result))
        } catch (e: Exception) {
            if (e is CancellationException) throw e // the holder's state below decides, not an interrupt flag
            post(EnrolScreenState.AttemptFailed)
        } finally {
            if (state is EnrolScreenState.Waiting) post(EnrolScreenState.AttemptFailed) // cancelled, or an Error
        }
    }

    /**
     * The screen of [result]. The T1.389 kinds show the nearest built screen until the PS-17 F1-F9 screens of T1.388b:
     * `CodeGone` the new-link text, the others the failed text.
     */
    private fun ended(result: EnrolResult): EnrolScreenState =
        when (result) {
            is EnrolResult.Stored -> EnrolScreenState.Success(result.deviceId, fingerprint)
            EnrolResult.NotUsable -> EnrolScreenState.NotUsable
            EnrolResult.AskNewLink, EnrolResult.CodeGone -> EnrolScreenState.AskNewLink
            EnrolResult.Failed, EnrolResult.Offline, EnrolResult.Unverified -> EnrolScreenState.AttemptFailed
            EnrolResult.Lost, is EnrolResult.Busy, EnrolResult.Cancelled -> EnrolScreenState.AttemptFailed
        }

    private fun post(next: EnrolScreenState) {
        state = next
        screen?.invoke(next)
        if (next is EnrolScreenState.Waiting) return
        synchronized(ends) { ends.toList().also { ends.clear() } }.forEach { it() }
    }

    private companion object {
        val ids = AtomicInteger()
    }
}
