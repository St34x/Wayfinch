// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import android.content.Context
import android.os.Looper
import app.hudcompanion.core.revoke.RevocationHook
import app.hudcompanion.hermeslink.enroll.EnrolEntry
import app.hudcompanion.hermeslink.identity.KeystoreSealer
import app.hudcompanion.hermeslink.identity.Sealer
import app.hudcompanion.hermeslink.link.files.RECEIVED_DIR
import app.hudcompanion.hermeslink.link.files.ReceivedFiles
import java.io.File
import java.util.concurrent.Executor

/**
 * The revocation's step-5 hook of the chat store (registered by [ChatEntry] through `registerContentWipe`): it wipes
 * [log] (view, key, every file) and throws when something is left, so the sequence logs it by type and the stored
 * revoked flag re-runs it at the next start.
 */
internal fun chatWipe(log: ChatLog): RevocationHook = RevocationHook { check(log.wipe()) { "not wiped: chat store" } }

/** Runs [build] (the process's chat entry) and only then [call]; a [build] that throws leaves [call] unrun. */
internal inline fun <T> chatFirst(
    build: () -> Unit,
    call: () -> T,
): T {
    build()
    return call()
}

/**
 * The one chat of the process: one [ChatLog] over one [ChatStore] in `filesDir`, sealed under its own Keystore key
 * [CHAT_KEY_ALIAS] (AES-256-GCM, non-exportable, no user authentication and no unlocked-device requirement, so an
 * answer that arrives while the phone is locked is still stored). Its wipe hook is registered before anything is
 * read; a revoked flag that is still set wipes the store before any read ([init]). Built by [get]; the enrolment
 * seam and the link's lookup run through [first], so step 5 holds the hook before the link's first start.
 */
internal class ChatEntry(
    ports: Ports,
    writer: Executor = chatStoreWriter(),
    notice: ReplyNotice? = null,
) {
    /** The process's revocation as the entry sees it: step 5 of the sequence and the stored revoked flag. */
    interface Revocation {
        fun register(hook: RevocationHook)

        fun revoked(): Boolean
    }

    /** The store's dir and sealer, the revocation, the dirs a store may never live under, the received files. */
    @Suppress("LongParameterList") // reason: the entry's fixed ports; the received files are the fifth, with a default
    class Ports(
        val dir: File,
        val sealer: Sealer,
        val revocation: Revocation,
        val refusedRoots: List<File> = emptyList(),
        val received: ReceivedFiles? = null,
    )

    /** The chat of the process; the chat screen and the voice chain read its `view`; `notice` shows reply notices. */
    val log: ChatLog =
        ChatLog(ChatStore(ports.dir, ports.sealer, ports.refusedRoots), writer = writer, notice = notice)

    /** The agent's files on the phone (the card row downloads into it); null where a test builds none. */
    val received: ReceivedFiles? = ports.received

    init {
        ports.revocation.register(chatWipe(log)) // before any read: a revocation from now on wipes it in the same run
        ports.received?.let { ports.revocation.register(receivedWipe(it)) } // the agent's files go with the chat
        if (ports.revocation.revoked()) log.wipe() else log.load()
    }

    companion object {
        private val lock = Any()

        @Volatile
        private var process: ChatEntry? = null

        /** The entry of this process, built on the first call from the application context; off the main thread. */
        fun get(context: Context): ChatEntry {
            check(!Looper.getMainLooper().isCurrentThread) { "the chat store opens off the main thread" }
            return process ?: synchronized(lock) {
                process ?: build(context.applicationContext).also { process = it }
            }
        }

        /** The entry if this process built one, else null; reads nothing (safe on the main thread). */
        fun peek(): ChatEntry? = process

        /** [call] only after this process's entry exists (its hook in step 5): the enrolment seam, the link lookup. */
        fun <T> first(
            context: Context,
            call: () -> T,
        ): T = chatFirst({ get(context) }, call)

        private fun build(app: Context): ChatEntry {
            val enrol = EnrolEntry.get(app)
            val revocation =
                object : Revocation {
                    override fun register(hook: RevocationHook) = enrol.registerContentWipe(hook)

                    override fun revoked(): Boolean = enrol.revoked()
                }
            val refused = listOf(app.cacheDir, app.codeCacheDir) // external storage is refused by its path anyway
            val received = ReceivedFiles(File(app.cacheDir, RECEIVED_DIR)) // app-private cache, never shared
            return ChatEntry(
                Ports(app.filesDir, KeystoreSealer(CHAT_KEY_ALIAS), revocation, refused, received),
                notice = ReplyNotifier(app),
            )
        }
    }
}
