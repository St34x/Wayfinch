// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * The plain bytes of a [ChatBook] before sealing: a version, the settings, the home lane, the names and unread maps,
 * then every message. Texts are length-prefixed UTF-8 of any length (no 64 KiB string limit, no count limit).
 */
internal object ChatCodec {
    private const val VERSION = 4
    private const val FILES_VERSION = 3 // his files only: no fileId, kind, expiry or expired mark yet
    private const val FIRST_VERSION = 1 // no agent picks in the file: nothing is switched, listed or seen yet
    private const val PICKS_VERSION = 2 // agent picks, no files on his messages yet

    fun encode(book: ChatBook): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            out.putSettings(book.settings)
            out.putText(book.homeLane)
            out.writeInt(book.names.size)
            book.names.forEach { (lane, name) ->
                out.putText(lane)
                out.putText(name)
            }
            out.writeInt(book.unread.size)
            book.unread.forEach { (lane, count) ->
                out.putText(lane)
                out.writeInt(count)
            }
            out.writeInt(book.messages.size)
            book.messages.forEach { out.putMessage(it) }
            out.putPicks(book.picks)
        }
        return bytes.toByteArray()
    }

    /** Throws for anything that is not exactly one book of this version or an earlier one (no trailing byte). */
    fun decode(bytes: ByteArray): ChatBook {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val version = input.readInt()
        if (version !in FIRST_VERSION..VERSION) throw IOException("version")
        val settings = input.takeSettings()
        val home = input.takeText()
        val names = List(input.count()) { input.required() to input.required() }.toMap()
        val unread = List(input.count()) { input.required() to input.readInt() }.toMap()
        val messages = List(input.count()) { input.takeMessage(version > PICKS_VERSION, version > FILES_VERSION) }
        val picks = if (version == FIRST_VERSION) AgentPicks() else input.takePicks()
        if (input.available() != 0) throw IOException("trailing")
        return ChatBook(messages, unread, names, home, settings, picks)
    }
}

private fun DataOutputStream.putPicks(picks: AgentPicks) {
    writeInt(picks.listed.size)
    picks.listed.forEach {
        putText(it.lane)
        putText(it.profile)
        putText(it.label)
        putText(it.about)
    }
    writeInt(picks.on.size)
    picks.on.forEach { putText(it) }
    writeInt(picks.seen.size)
    picks.seen.forEach { putText(it) }
}

private fun DataInputStream.takePicks(): AgentPicks {
    val listed = List(count()) { ListedAgent(required(), required(), takeText(), takeText()) }
    val on = List(count()) { required() }.toSet()
    val seen = List(count()) { required() }.toSet()
    return AgentPicks(listed, on, seen)
}

private fun DataOutputStream.putMessage(m: ChatMessage) {
    putText(m.id)
    writeLong(m.time)
    writeBoolean(m.mine)
    putText(m.lane)
    putText(m.agent)
    writeInt(m.origin.ordinal)
    putText(m.text)
    putText(m.corr)
    writeInt(m.state.ordinal)
    writeInt(m.notSent?.ordinal ?: -1)
    writeInt(m.parts.size)
    m.parts.forEach { putText(it) }
    writeInt(m.files.size)
    m.files.forEach {
        putText(it.name)
        writeLong(it.size ?: -1L)
        putText(it.mime)
        putText(it.fileId)
        putText(it.kind)
        writeLong(it.expiresAt ?: -1L)
        writeBoolean(it.expired)
    }
}

/** One message; [withFiles] from version 3 on, the agent's file fields ([withIds]) from version 4 on. */
private fun DataInputStream.takeMessage(
    withFiles: Boolean,
    withIds: Boolean,
): ChatMessage =
    ChatMessage(
        id = required(),
        time = readLong(),
        mine = readBoolean(),
        lane = takeText(),
        agent = takeText(),
        origin = ChatOrigin.entries[readInt()],
        text = required(),
        corr = takeText(),
        state = ChatState.entries[readInt()],
        notSent = readInt().takeIf { it >= 0 }?.let { NotSentReason.entries[it] },
        parts = List(count()) { required() },
        files =
            List(if (withFiles) count() else 0) {
                val file = ChatFile(required(), readLong().takeIf { it >= 0 }, takeText())
                if (!withIds) {
                    file
                } else {
                    file.copy(
                        fileId = takeText(),
                        kind = takeText(),
                        expiresAt = readLong().takeIf { it >= 0 },
                        expired = readBoolean(),
                    )
                }
            },
    )

private fun DataOutputStream.putSettings(s: ChatSettings) {
    val (kind, value) =
        when (val rule = s.history) {
            HistoryRule.KeepAll -> 0 to 0
            is HistoryRule.LastDays -> 1 to rule.days
            is HistoryRule.LastMessages -> 2 to rule.count
        }
    writeInt(kind)
    writeInt(value)
    writeInt(s.allWritesTo.ordinal)
    writeInt(s.voiceTo.ordinal)
}

private fun DataInputStream.takeSettings(): ChatSettings {
    val kind = readInt()
    val value = readInt()
    val history =
        when (kind) {
            0 -> HistoryRule.KeepAll
            1 -> HistoryRule.LastDays(value)
            2 -> HistoryRule.LastMessages(value)
            else -> throw IOException("history")
        }
    return ChatSettings(history, Addressee.entries[readInt()], Addressee.entries[readInt()])
}

/** A text of any length, or null (length -1). */
private fun DataOutputStream.putText(value: String?) {
    if (value == null) return writeInt(-1)
    val utf8 = value.toByteArray(Charsets.UTF_8)
    writeInt(utf8.size)
    write(utf8)
}

private fun DataInputStream.takeText(): String? {
    val size = readInt()
    if (size == -1) return null
    if (size < 0 || size > available()) throw IOException("length")
    return ByteArray(size).also { readFully(it) }.toString(Charsets.UTF_8)
}

private fun DataInputStream.required(): String = takeText() ?: throw IOException("missing")

/** A count: never negative, never more than the bytes left (a damaged file stops here, nothing is guessed). */
private fun DataInputStream.count(): Int {
    val count = readInt()
    if (count < 0 || count > available()) throw IOException("count")
    return count
}
