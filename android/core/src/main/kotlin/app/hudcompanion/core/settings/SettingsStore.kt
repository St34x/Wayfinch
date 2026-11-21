// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

import java.util.concurrent.CopyOnWriteArrayList

/** Where the values live (app-private preferences in the app): text by key name, absent when never written. */
public interface SettingsStorage {
    public fun read(name: String): String?

    /** Stores [text] under [name]; throws when it cannot. */
    public fun write(
        name: String,
        text: String,
    )
}

/** The one-line log. A line holds the event and a key name, never a value. */
public fun interface SettingsLog {
    public fun line(text: String)
}

/** A stored value that differs from the one before; [text] is the canonical text. */
public data class SettingChange(
    public val name: String,
    public val text: String,
)

public enum class SetOutcome {
    /** The value was valid as given. */
    STORED,

    /** The value was out of range or malformed: the nearest allowed one (a range) or the default was stored. */
    CLAMPED,

    /** The key is unknown, or a module key its module does not declare: nothing was stored. */
    REFUSED,
}

/**
 * The core settings store (T1.79a): typed keys ([SettingKeys]), values kept as canonical text in [storage], so a new
 * store over the same storage (a restart) reads the same values. An unknown key is refused. A value outside the allowed
 * ones is clamped, with one log line `settings clamped <key>` (on a read of a stored value once per distinct text).
 * `modules.<id>.<field>` keys are checked against the schema [moduleSchemas] gives for the module id (null: none
 * declared, the key is refused). Reads and writes may come from any thread; listeners run on the writer's thread.
 */
public class SettingsStore(
    private val storage: SettingsStorage,
    private val log: SettingsLog,
    private val moduleSchemas: (String) -> ModuleSettingsSchema? = { null },
) {
    private val lock = Any()
    private val reported = mutableMapOf<String, String>()
    private val listeners = CopyOnWriteArrayList<(SettingChange) -> Unit>()
    private val fixed = SettingKeys.fixed.associateBy { it.name }

    /** The stored value of [key], or its default when nothing is stored or the stored text is not valid. */
    public fun <T> get(key: SettingKey<T>): T {
        val stored = synchronized(lock) { storage.read(key.name) } ?: return key.default
        val parsed = key.codec.parse(stored)
        if (!parsed.exact) reportOnce(key.name, stored)
        return parsed.value
    }

    public fun <T> set(
        key: SettingKey<T>,
        value: T,
    ): SetOutcome = put(key, key.codec.format(value))

    /** The canonical text of the key [name] (the default when unset), or null for an unknown key. */
    public fun getText(name: String): String? = resolve(name)?.let { render(it) }

    /** Stores [text] under [name]; [SetOutcome.REFUSED] for an unknown key. */
    public fun setText(
        name: String,
        text: String,
    ): SetOutcome {
        val key = resolve(name)
        if (key == null) {
            log.line("settings refused")
            return SetOutcome.REFUSED
        }
        return put(key, text)
    }

    /** Calls [listener] after every stored change; close the result to stop. A listener must not throw. */
    public fun observe(listener: (SettingChange) -> Unit): AutoCloseable {
        listeners.add(listener)
        return AutoCloseable { listeners.remove(listener) }
    }

    private fun resolve(name: String): SettingKey<*>? =
        fixed[name] ?: faceSlotsKey(name) ?: fillerWordsKey(name) ?: moduleKey(name, moduleSchemas)

    private fun <T> render(key: SettingKey<T>): String = key.codec.format(get(key))

    private fun <T> put(
        key: SettingKey<T>,
        text: String,
    ): SetOutcome {
        val parsed = key.codec.parse(text)
        val change = synchronized(lock) { write(key, parsed) }
        change?.let { c -> listeners.forEach { it(c) } }
        return if (parsed.exact) SetOutcome.STORED else SetOutcome.CLAMPED
    }

    private fun <T> write(
        key: SettingKey<T>,
        parsed: Parsed<T>,
    ): SettingChange? {
        if (!parsed.exact) log.line("settings clamped ${key.name}")
        val canonical = key.codec.format(parsed.value)
        val stored = storage.read(key.name)
        val defaultText = key.codec.format(key.default)
        if (stored == canonical || (stored == null && canonical == defaultText)) return null
        storage.write(key.name, canonical)
        val before = stored?.let { key.codec.format(key.codec.parse(it).value) } ?: defaultText
        return if (before == canonical) null else SettingChange(key.name, canonical)
    }

    private fun reportOnce(
        name: String,
        stored: String,
    ) {
        val fresh = synchronized(reported) { reported.put(name, stored) != stored }
        if (fresh) log.line("settings clamped $name")
    }
}
