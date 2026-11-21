// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.settings

import android.content.Context
import android.content.SharedPreferences
import app.hudcompanion.core.settings.SettingsStorage

/**
 * The settings in app-private preferences (`settings`, T1.79a): one string per key name, outside every backup domain
 * (SAT-PL-06). A write is `apply()`: it is in memory at once and on disk soon, which is enough for display and talk
 * settings (a kill in that gap loses the last change; nothing here is a security setting). [durable] = `commit()`:
 * the write is on disk when it returns (the notification `msg_id` high-water integer, which must never go back).
 *
 * [follow] set: this storage serves each name as it last read or wrote it, and a change another writer (another
 * `SettingsStore` over the same file, e.g. a settings page) makes to such a name is handed to [follow] with the new
 * text (main thread), so the `SettingsStore` over this storage can take it in and tell its observers
 * (`store.setText(name, text)`). Names this storage never served are not handed on.
 */
internal class PrefsSettingsStorage(
    context: Context,
    private val durable: Boolean = false,
    private val follow: ((name: String, text: String) -> Unit)? = null,
) : SettingsStorage {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val seen = mutableMapOf<String, String?>()

    // kept in a field: the preferences hold their listeners weakly
    private val others =
        follow?.let { SharedPreferences.OnSharedPreferenceChangeListener { _, name -> name?.let(::changed) } }

    init {
        SettingRenames.move(prefs) // before anyone reads: a renamed key keeps his stored value
        others?.let(prefs::registerOnSharedPreferenceChangeListener)
    }

    /** A value of another type under the name (a damaged file) reads as absent, so the default is served. */
    override fun read(name: String): String? {
        if (follow == null) return stored(name)
        return synchronized(seen) { if (name in seen) seen[name] else stored(name).also { seen[name] = it } }
    }

    override fun write(
        name: String,
        text: String,
    ) {
        if (follow != null) synchronized(seen) { seen[name] = text } // before the write: our own change is no other's
        val edit = prefs.edit().putString(name, text)
        if (durable) check(edit.commit()) { "settings write failed" } else edit.apply()
    }

    private fun stored(name: String): String? = prefs.all[name] as? String

    private fun changed(name: String) {
        val text = stored(name) ?: return
        val other = synchronized(seen) { name in seen && seen[name] != text }
        if (other) follow?.invoke(name, text)
    }

    private companion object {
        const val FILE = "settings"
    }
}
