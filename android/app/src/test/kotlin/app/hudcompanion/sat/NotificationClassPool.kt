// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.util.zip.ZipFile

/** One member reference of a class file: the owner's internal name and the member name (a field or a method). */
internal data class MemberRef(
    val owner: String,
    val name: String,
)

/** What one class file references: its name and super class, the member refs, class entries, all UTF-8 and strings. */
internal data class ClassRefs(
    val name: String,
    val superName: String?,
    val members: List<MemberRef>,
    val classes: Set<String>,
    val utf8: List<String>,
    val strings: List<String>,
)

/** Reads the constant pool of a class file (JVMS 4.4), stdlib only: the references the hard rules match on. */
internal object ClassPool {
    private const val MAGIC = 0xCAFEBABE.toInt()
    private const val UTF8 = 1
    private const val CLASS = 7
    private const val STRING = 8
    private const val METHOD_HANDLE = 15
    private val MEMBER_TAGS = setOf(9, 10, 11)
    private val ONE_U2 = setOf(CLASS, STRING, 16, 19, 20)
    private val TWO_U2 = setOf(9, 10, 11, 12, 17, 18)
    private val ONE_U4 = setOf(3, 4)
    private val ONE_U8 = setOf(5, 6)

    /** The constant pool as parallel arrays: tag, first and second index, UTF-8 text. */
    private class Pool(
        size: Int,
    ) {
        val tags = IntArray(size)
        val first = IntArray(size)
        val second = IntArray(size)
        val text = arrayOfNulls<String>(size)
    }

    fun read(bytes: ByteArray): ClassRefs {
        val d = DataInputStream(ByteArrayInputStream(bytes))
        check(d.readInt() == MAGIC) { "not a class file" }
        d.readUnsignedShort()
        d.readUnsignedShort()
        val pool = Pool(d.readUnsignedShort())
        fill(pool, d)
        d.readUnsignedShort()
        val self = className(pool, d.readUnsignedShort())
        val superIndex = d.readUnsignedShort()
        return refs(pool, self, if (superIndex == 0) null else className(pool, superIndex))
    }

    private fun fill(
        pool: Pool,
        d: DataInputStream,
    ) {
        var i = 1
        while (i < pool.tags.size) {
            val tag = d.readUnsignedByte()
            pool.tags[i] = tag
            when (tag) {
                UTF8 -> {
                    pool.text[i] = d.readUTF()
                }

                in ONE_U2 -> {
                    pool.first[i] = d.readUnsignedShort()
                }

                in TWO_U2 -> {
                    pool.first[i] = d.readUnsignedShort()
                    pool.second[i] = d.readUnsignedShort()
                }

                in ONE_U4 -> {
                    d.readInt()
                }

                in ONE_U8 -> {
                    d.readLong()
                    i++
                }

                METHOD_HANDLE -> {
                    d.readUnsignedByte()
                    pool.first[i] = d.readUnsignedShort()
                }

                else -> {
                    error("unknown constant tag $tag")
                }
            }
            i++
        }
    }

    private fun className(
        pool: Pool,
        index: Int,
    ): String = checkNotNull(pool.text[pool.first[index]])

    private fun refs(
        pool: Pool,
        self: String,
        superName: String?,
    ): ClassRefs {
        val indices = 1 until pool.tags.size
        val members =
            indices.filter { pool.tags[it] in MEMBER_TAGS }.map {
                MemberRef(className(pool, pool.first[it]), checkNotNull(pool.text[pool.first[pool.second[it]]]))
            }
        return ClassRefs(
            name = self,
            superName = superName,
            members = members,
            classes = indices.filter { pool.tags[it] == CLASS }.map { className(pool, it) }.toSet(),
            utf8 = indices.mapNotNull { pool.text[it] },
            strings = indices.filter { pool.tags[it] == STRING }.mapNotNull { pool.text[pool.first[it]] },
        )
    }

    /** Every class file under the package [prefix] (internal form) of the class path [entries] (dirs and jars). */
    fun scan(
        entries: List<File>,
        prefix: String,
    ): List<ClassRefs> = entries.flatMap { entry -> classFiles(entry, prefix) }.map { read(it) }

    private fun classFiles(
        entry: File,
        prefix: String,
    ): List<ByteArray> =
        when {
            entry.isDirectory -> {
                File(entry, prefix)
                    .walkTopDown()
                    .filter { it.isFile && it.extension == "class" }
                    .map { it.readBytes() }
                    .toList()
            }

            entry.isFile && entry.extension == "jar" -> {
                jarClasses(entry, prefix)
            }

            else -> {
                emptyList()
            }
        }

    private fun jarClasses(
        jar: File,
        prefix: String,
    ): List<ByteArray> =
        ZipFile(jar).use { zip ->
            zip
                .entries()
                .toList()
                .filter { it.name.startsWith(prefix) && it.name.endsWith(".class") }
                .map { e -> zip.getInputStream(e).use { it.readBytes() } }
        }
}
