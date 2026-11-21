// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.revoke

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** An in-memory [SharedPreferences] (Proxy): `commit()` can be made to fail, or the read to throw. */
class FakePrefs {
    private val data = mutableMapOf<String, String>()
    private val staged = mutableMapOf<String, String?>()
    private val disk = mutableMapOf<String, String>()
    val applies = AtomicInteger()

    /** Every `getString` (`read KEY`) and `commit` (`commit`), in order (SF-3: what the start check reads first). */
    val log = CopyOnWriteArrayList<String>()

    @Volatile
    var commitResult = true

    @Volatile
    var readFails = false

    /** Android's `commit()`: the in-memory map changes even when the disk write (the result) fails (SEC SF-2). */
    @Volatile
    var aosp = false

    private val editor: SharedPreferences.Editor =
        proxy(SharedPreferences.Editor::class.java) { name, args, self ->
            when (name) {
                "putString" -> self.also { staged[args[0] as String] = args[1] as String? }
                "remove" -> self.also { staged[args[0] as String] = null }
                "commit" -> commit()
                "apply" -> Unit.also { applies.incrementAndGet() }.also { flush() }
                else -> error("unexpected Editor.$name")
            }
        }

    val prefs: SharedPreferences =
        proxy(SharedPreferences::class.java) { name, args, _ ->
            when (name) {
                "getString" -> read(args[0] as String)
                "edit" -> editor
                else -> error("unexpected SharedPreferences.$name")
            }
        }

    /** The stored text of [key], read around the fake's own failure switches. */
    fun raw(key: String): String? = data[key]

    /** Empties the file, as Android does when it cannot parse the preference XML (SEC SF-3). */
    fun empty() = data.clear()

    private fun read(key: String): String? {
        log.add("read $key")
        if (readFails) throw ClassCastException("unreadable")
        return data[key]
    }

    /** What a successful commit wrote to the file (SEC SF-11): AOSP writes the whole in-memory map. */
    fun onDisk(key: String): String? = disk[key]

    /** A new process over the same file: it starts with what is on disk, not what was only in memory. */
    fun restarted(): FakePrefs = FakePrefs().also { it.data.putAll(disk) }.also { it.disk.putAll(disk) }

    private fun commit(): Boolean {
        log.add("commit")
        if (commitResult || aosp) flush() else staged.clear()
        if (commitResult) {
            disk.clear()
            disk.putAll(data)
        }
        return commitResult
    }

    private fun flush() {
        staged.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
        staged.clear()
    }

    private fun <T> proxy(
        type: Class<T>,
        handler: (String, Array<Any?>, Any) -> Any?,
    ): T =
        checkNotNull(
            type.cast(
                Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
                    handler(method.name, args ?: emptyArray(), self)
                },
            ),
        )
}
