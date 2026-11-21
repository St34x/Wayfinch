// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.DataOutputStream
import java.io.File
import java.security.SecureRandom

/** SAT-DT-264-05 and the spec's "damaged file -> empty": every kind of unreadable file reads as empty, never throws. */
class StoreDamageTest {
    @TempDir
    lateinit var dir: File

    private val hostile = "hostile-" + SecureRandom().nextInt(1_000_000)

    private fun sealedWith(
        rig: SpyRig,
        build: DataOutputStream.() -> Unit,
    ): ByteArray = rig.sealer.seal(plainBytes(build))

    private fun assertDamaged(
        rig: SpyRig,
        label: String,
        bytes: ByteArray,
    ) {
        itemsFile(dir).parentFile.mkdirs()
        itemsFile(dir).writeBytes(bytes)
        rig.lines.clear()
        val store = rig.store()
        assertEquals(TodoList.EMPTY, store.load(), label)
        assertEquals(1, rig.lines.size, "$label: ${rig.lines}")
        assertTrue(rig.lines.single().startsWith("todo store unreadable"), "$label: ${rig.lines}")
        assertTrue(rig.lines.none { it.contains(hostile) }, label)
        val fresh = (TodoList.EMPTY.add("fresh") as Edit.Done).list
        assertTrue(store.save(fresh), "$label: save after damage")
        val reloaded = rig.store().load()
        assertEquals(listOf("fresh"), reloaded.items.map { it.title }, label)
    }

    @Test
    fun `short, flipped, foreign and unsealed files read as empty with one log line and the next save repairs them`() {
        val rig = SpyRig(dir)
        rig.book().add("good")
        val good = itemsFile(dir).readBytes()
        val flip = { at: Int -> good.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() } }
        val cases =
            mapOf(
                "zero bytes" to ByteArray(0),
                "one byte" to ByteArray(1) { 7 },
                "shorter than the nonce" to good.copyOf(11),
                "truncated tag" to good.copyOf(good.size - 1),
                "flip first byte" to flip(0),
                "flip middle byte" to flip(good.size / 2),
                "flip last byte" to flip(good.size - 1),
                "other key" to SoftSealer().seal(plainBytes { header(1, 0) }),
                "unsealed plain list" to plainBytes { header(1, 0) },
            )
        cases.forEach { (label, bytes) -> assertDamaged(rig, label, bytes) }
    }

    @Test
    fun `an authentic file with a wrong shape or a list over the caps reads as empty`() {
        val rig = SpyRig(dir)
        val long = "x".repeat(MAX_TITLE + 1)
        val cases =
            mapOf(
                "version 2" to sealedWith(rig) { header(2, 0) },
                "count over the cap" to sealedWith(rig) { header(1, MAX_ITEMS + 1) },
                "51 real items" to
                    sealedWith(rig) {
                        header(1, MAX_ITEMS + 1)
                        repeat(MAX_ITEMS + 1) { item(it + 1L, "n$it") }
                    },
                "negative count" to sealedWith(rig) { header(1, -1) },
                "count larger than the items" to
                    sealedWith(rig) {
                        header(1, 2)
                        item(1, hostile)
                    },
                "trailing byte" to
                    sealedWith(rig) {
                        header(1, 0)
                        writeByte(9)
                    },
                "blank title" to
                    sealedWith(rig) {
                        header(1, 1)
                        item(1, "   ")
                    },
                "title over the cap" to
                    sealedWith(rig) {
                        header(1, 1)
                        item(1, long)
                    },
                "due out of range" to
                    sealedWith(rig) {
                        header(1, 1)
                        item(1, hostile, Long.MAX_VALUE)
                    },
                "cut inside a title" to
                    sealedWith(rig) {
                        header(1, 1)
                        writeLong(1)
                        writeShort(40)
                    },
            )
        cases.forEach { (label, bytes) -> assertDamaged(rig, label, bytes) }
    }

    @Test
    fun `a file one byte over the bound is not even opened, a file at the bound is tried and counts as damaged`() {
        val rig = SpyRig(dir)
        itemsFile(dir).parentFile.mkdirs()
        itemsFile(dir).writeBytes(ByteArray((MAX_STORE_BYTES + 1).toInt()))
        assertEquals(TodoList.EMPTY, rig.store().load())
        assertEquals(0, rig.sealer.opens, "an oversized file must not be read")
        assertEquals(listOf("todo store unreadable error=size"), rig.lines)
        rig.lines.clear()
        itemsFile(dir).writeBytes(ByteArray(MAX_STORE_BYTES.toInt()))
        assertEquals(TodoList.EMPTY, rig.store().load())
        assertEquals(1, rig.sealer.opens)
        assertEquals(1, rig.lines.size)
    }

    @Test
    fun `a one MiB store file and a directory in the place of the file read as empty`() {
        val rig = SpyRig(dir)
        itemsFile(dir).parentFile.mkdirs()
        itemsFile(dir).writeBytes(ByteArray(1024 * 1024) { 0x5a })
        assertEquals(TodoList.EMPTY, rig.store().load())
        assertEquals(1, rig.lines.size)
        itemsFile(dir).delete()
        itemsFile(dir).mkdirs()
        assertEquals(TodoList.EMPTY, rig.store().load())
        assertEquals(2, rig.lines.size)
    }
}
