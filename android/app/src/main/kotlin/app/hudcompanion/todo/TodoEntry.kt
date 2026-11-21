// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import android.app.AlarmManager
import android.content.Context
import android.os.Looper
import app.hudcompanion.core.revoke.RevocationHook
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.hermeslink.enroll.EnrolEntry
import app.hudcompanion.hermeslink.identity.KeystoreSealer
import app.hudcompanion.modules.todo.KEY_ALIAS
import app.hudcompanion.modules.todo.NextAlarm
import app.hudcompanion.modules.todo.Sealer
import app.hudcompanion.modules.todo.TODO_MANIFEST
import app.hudcompanion.modules.todo.TodoBook
import app.hudcompanion.modules.todo.TodoLog
import app.hudcompanion.modules.todo.TodoModule
import app.hudcompanion.modules.todo.TodoStore
import app.hudcompanion.service.GlassesOwner
import java.io.File
import java.time.LocalDateTime
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The revocation's step-5 hook of the to-do store (T1.24c step list, REV R5: registered by `:app`, the only place
 * that wires a module): it wipes [book] and throws when something is left, so the sequence logs it by type. Step 0
 * stored the revoked flag before it runs, and a set flag re-runs the whole sequence at the next start (SAT-DT-264-03).
 */
internal fun todoWipe(book: TodoBook): RevocationHook =
    RevocationHook { check(book.wipe()) { "not wiped: todo store" } }

/** [todoWipe] registered on [sequence] in step 5; the tests drive the real sequence through it. */
internal fun registerTodoWipe(
    sequence: RevocationSequence,
    book: TodoBook,
) = sequence.register(RevocationStep.WIPE_CONTENT, todoWipe(book))

/**
 * Runs [build] (the process's to-do graph) and only then [call]; a [build] that throws leaves [call] unrun, so the
 * caller fails closed (SEC-264b-B1, see [TodoEntry.first]).
 */
internal inline fun <T> todoFirst(
    build: () -> Unit,
    call: () -> T,
): T {
    build()
    return call()
}

/**
 * The one to-do graph of the process (SEC S1 = REV R1): exactly one [TodoBook] over the sealed store, and that same
 * book reaches the revocation's step-5 hook ([ContentWipe.register]), the module and its widget ([module]) and the
 * PD-07 page ([book]); nothing else builds a book. [glances] is the module's glance port (SEC S5). Built by [get].
 */
public class TodoEntry internal constructor(
    ports: Ports,
) {
    /** The process's revocation as the entry sees it: step 5 of the sequence and the stored revoked flag. */
    internal interface ContentWipe {
        fun register(hook: RevocationHook)

        fun revoked(): Boolean
    }

    /** What the entry needs from the process: the store's directory and sealer, the alarm, the revocation. */
    internal class Ports(
        val dir: File,
        val sealer: Sealer,
        val alarm: NextAlarm,
        val wipe: ContentWipe,
    )

    /** The one book; the PD-07 page edits through it. */
    public val book: TodoBook = TodoBook(TodoStore(ports.dir, ports.sealer, NO_LOG))

    /** The module over [book]; its widget is the card of `dashboard.cards`. */
    public val module: TodoModule = TodoModule(book, ports.alarm)

    /** The glance port the host passes to [module] in its context (non-blocking, see [GlanceMailbox]). */
    public val glances: GlanceMailbox = GlanceMailbox(TODO_MANIFEST)

    private val alarm: NextAlarm = ports.alarm
    private val watchers = CopyOnWriteArrayList<() -> Unit>()

    init {
        book.onChange { watchers.forEach { it() } } // the one listener on the book; pages watch through [watch]
        ports.wipe.register(todoWipe(book))
        // registered late: the process's start re-run may have passed already, so a set flag wipes here too
        if (ports.wipe.revoked()) book.wipe()
    }

    /** The phone's next alarm now (the PD-07 `Next alarm` row), or null when none is set; a system call, no I/O. */
    public fun nextAlarm(): LocalDateTime? = alarm.next()

    /**
     * Calls [listener] after every change of the list (an edit or the revocation's wipe) and every next-alarm change,
     * on the thread that caused it; returns the function that stops it. The PD-07 page watches while it is shown.
     */
    public fun watch(listener: () -> Unit): () -> Unit {
        watchers += listener
        return { watchers -= listener }
    }

    /** The next-alarm change broadcast: the module publishes both glances again and the watchers hear it. */
    public fun onAlarmChanged() {
        module.refresh()
        watchers.forEach { it() }
    }

    public companion object {
        /** The store's log: none in `:app` yet (only `AppLog` writes to Logcat); a failed wipe is logged by type. */
        private val NO_LOG = TodoLog {}

        private val lock = Any()

        @Volatile
        private var process: TodoEntry? = null

        /** The entry of this process, built on the first call from the application context; off the main thread. */
        public fun get(context: Context): TodoEntry {
            check(!Looper.getMainLooper().isCurrentThread) { "the to-do store opens off the main thread" }
            return process ?: synchronized(lock) {
                process ?: build(context.applicationContext).also { process = it }
            }
        }

        /**
         * SEC-264b-B1: the app's enrolment seam (`EnrolStarter`, which the router, the boot receiver, the link start
         * and the enrolment screen all pass through) runs each facade [call] only after this process's entry exists.
         * So step 5 holds the to-do hook before the facade's first start re-run, and a revoked flag that is still set
         * wipes the store ([TodoEntry] init) before an enrolment can clear the flag. Off the main thread, like [get].
         */
        internal fun <T> first(
            context: Context,
            call: () -> T,
        ): T = todoFirst({ get(context) }, call)

        private fun build(app: Context): TodoEntry {
            val enrol = EnrolEntry.get(app)
            val wipe =
                object : ContentWipe {
                    override fun register(hook: RevocationHook) = enrol.registerContentWipe(hook)

                    override fun revoked(): Boolean = enrol.revoked()
                }
            val alarms = app.getSystemService(AlarmManager::class.java)
            val entry = TodoEntry(Ports(app.filesDir, keystoreSealer(), SystemNextAlarm(alarms), wipe))
            NextAlarmReceiver(entry::onAlarmChanged).listen(app)
            TodoWidgetFeed.follow(entry, GlassesOwner.widgetEntries) // the glasses widget entries follow the open items
            return entry
        }

        /** The link module's `AndroidKeyStore` AES-256-GCM sealer under the store's own alias [KEY_ALIAS]. */
        private fun keystoreSealer(): Sealer {
            val keystore = KeystoreSealer(KEY_ALIAS)
            return object : Sealer {
                override fun seal(plain: ByteArray): ByteArray = keystore.seal(plain)

                override fun open(sealed: ByteArray): ByteArray = keystore.open(sealed)

                override fun destroy() = keystore.destroy()
            }
        }
    }
}
