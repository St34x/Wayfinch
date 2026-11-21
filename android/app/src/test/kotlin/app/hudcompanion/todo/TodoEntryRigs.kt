// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import app.hudcompanion.core.revoke.PersistedRevokedFlag
import app.hudcompanion.core.revoke.RevocationHook
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.core.revoke.RevokedFlagStorage
import app.hudcompanion.moduleapi.ModuleContext
import app.hudcompanion.moduleapi.glance.GlancePort
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.modules.todo.Edit
import app.hudcompanion.modules.todo.NextAlarm
import app.hudcompanion.modules.todo.Refusal
import app.hudcompanion.modules.todo.SoftSealer
import app.hudcompanion.modules.todo.TodoBook
import app.hudcompanion.modules.todo.TodoLog
import app.hudcompanion.modules.todo.TodoStore
import app.hudcompanion.modules.todo.add
import app.hudcompanion.modules.todo.canary
import java.io.File
import java.lang.reflect.Proxy

/** A revocation sequence whose step 0 stores the flag, with its log lines. */
class SequenceRig {
    private val stored = arrayOfNulls<String>(1)
    val flag =
        PersistedRevokedFlag(
            object : RevokedFlagStorage {
                override fun load(): String? = stored[0]

                override fun save(revokedIdentity: String?) {
                    stored[0] = revokedIdentity
                }
            },
        )
    val lines = mutableListOf<String>()
    val sequence =
        RevocationSequence(flag) { lines += it }.apply {
            register(RevocationStep.PERSIST_FLAG) { flag.set("d".repeat(64)) }
        }
}

/** The app wiring over [dir] with a test sealer, the hook registered on [seq]'s real sequence. */
class EntryRig(
    val dir: File,
    val sealer: SoftSealer = SoftSealer(),
    revoked: Boolean = false,
    alarm: NextAlarm = NextAlarm { null },
) {
    val seq: SequenceRig = SequenceRig()
    private val wipe =
        object : TodoEntry.ContentWipe {
            override fun register(hook: RevocationHook) = seq.sequence.register(RevocationStep.WIPE_CONTENT, hook)

            override fun revoked(): Boolean = revoked
        }
    val entry = TodoEntry(TodoEntry.Ports(dir, sealer, alarm, wipe))

    /** A fresh book over the same files: what the next process start reads. */
    fun reopened(): TodoBook = TodoBook(TodoStore(dir, sealer, TodoLog {}))
}

/** A module context that has only [glances]; any other port is a test error. */
fun contextWith(glances: GlancePort): ModuleContext =
    Proxy.newProxyInstance(ModuleContext::class.java.classLoader, arrayOf(ModuleContext::class.java)) { _, method, _ ->
        if (method.name == "getGlances") glances else error("port not used: ${method.name}")
    } as ModuleContext

/** A glance port that records every value. */
class RecordingPort : GlancePort {
    val seen = mutableListOf<Pair<String, GlanceValue?>>()

    override fun publish(
        kind: String,
        value: GlanceValue?,
    ) {
        synchronized(seen) { seen += kind to value }
    }
}

/** Two items with run-time canary titles; returns the titles and the id of the first. */
fun TodoBook.seed(): Pair<List<String>, Long> {
    val titles = listOf(canary(), canary())
    titles.forEach { add(it) }
    return titles to list.items.first().id
}

fun Edit.refusal(): Refusal? = (this as? Edit.Refused)?.reason
