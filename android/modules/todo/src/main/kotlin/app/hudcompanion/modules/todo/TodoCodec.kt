// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The plain bytes of a list before sealing: version, count, then id, title, done and the optional due per item. */
internal object TodoCodec {
    private const val VERSION = 1

    fun encode(list: TodoList): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            out.writeInt(list.items.size)
            list.items.forEach { item ->
                out.writeLong(item.id)
                out.writeUTF(item.title)
                out.writeBoolean(item.done)
                out.writeBoolean(item.due != null)
                item.due?.let { out.writeLong(it.toEpochSecond(ZoneOffset.UTC)) }
            }
        }
        return bytes.toByteArray()
    }

    /** Throws for anything that is not exactly one list within the caps (no trailing byte either). */
    fun decode(bytes: ByteArray): TodoList {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val version = input.readInt()
        val count = input.readInt()
        if (version != VERSION || count !in 0..MAX_ITEMS) throw IOException("header")
        val items = List(count) { readItem(input) }
        if (input.available() != 0) throw IOException("trailing")
        return TodoList(items) // its init refuses a title over the caps
    }

    private fun readItem(input: DataInputStream): TodoItem {
        val id = input.readLong()
        val title = input.readUTF()
        val done = input.readBoolean()
        val due = if (input.readBoolean()) LocalDateTime.ofEpochSecond(input.readLong(), 0, ZoneOffset.UTC) else null
        return TodoItem(id, title, done, due)
    }
}
