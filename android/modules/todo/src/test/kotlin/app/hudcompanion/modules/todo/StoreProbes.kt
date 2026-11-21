// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

/** A sealer that counts opens, can refuse to seal and runs [atDestroy] at the moment the key is destroyed. */
class SpySealer(
    val inner: SoftSealer = SoftSealer(),
) : Sealer {
    var opens = 0
    var failSeal = false
    var atDestroy: () -> Unit = {}

    override fun seal(plain: ByteArray): ByteArray {
        check(!failSeal) { "seal refused" }
        return inner.seal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray {
        opens++
        return inner.open(sealed)
    }

    override fun destroy() {
        atDestroy()
        inner.destroy()
    }
}

/** The files the store keeps under its directory, named in the store's KDoc. */
fun itemsFile(dir: File): File = File(dir, "todo/items.bin")

fun pendingFlag(dir: File): File = File(dir, "todo/wipe-pending")

fun tempFile(dir: File): File = File(dir, "todo/items.bin.tmp")

/** A store over [dir] with its own lines; the sealer is the caller's. */
class SpyRig(
    val dir: File,
    val sealer: SpySealer = SpySealer(),
) {
    val lines = mutableListOf<String>()

    fun store(): TodoStore = TodoStore(dir, sealer, TodoLog { lines += it })

    fun book(): TodoBook = TodoBook(store())

    /** Every file under [dir] by relative path. */
    fun paths(): Set<String> =
        dir
            .walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(dir).path }
            .toSet()
}

/** The titles and ids of the book's list, in order. */
val TodoBook.titles: List<String> get() = list.items.map { it.title }

val TodoBook.ids: List<Long> get() = list.items.map { it.id }

/** Plain store bytes in the layout the store's codec writes (version, count, then per item), built by hand. */
fun plainBytes(build: DataOutputStream.() -> Unit): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use(build)
    return bytes.toByteArray()
}

fun DataOutputStream.header(
    version: Int,
    count: Int,
) {
    writeInt(version)
    writeInt(count)
}

fun DataOutputStream.item(
    id: Long,
    title: String,
    dueEpochSecond: Long? = null,
) {
    writeLong(id)
    writeUTF(title)
    writeBoolean(false)
    writeBoolean(dueEpochSecond != null)
    dueEpochSecond?.let { writeLong(it) }
}
