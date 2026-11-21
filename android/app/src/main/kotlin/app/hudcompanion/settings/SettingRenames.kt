// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.settings

import android.content.SharedPreferences
import app.hudcompanion.core.settings.SettingKeys

/**
 * Stored setting names that were renamed: each old name's text moves once to its new name when the preferences are
 * opened ([PrefsSettingsStorage]), so a value he stored under the old name is kept. A text stored under the new name
 * already wins (his later choice); the old name is removed either way. A value of another type under the old name (a
 * damaged file) reads as absent anyway and is left as it is.
 */
internal object SettingRenames {
    /** Old stored name -> new name. */
    val NAMES: Map<String, String> =
        mapOf("link.even_ai_page_beat" to SettingKeys.LINK_NATIVE_AI_PAGE_BEAT.name)

    /** Moves every old name in [prefs] to its new name; writes nothing when no old name is stored. */
    fun move(prefs: SharedPreferences) {
        val all = prefs.all
        val old = NAMES.keys.filter { all[it] is String }
        if (old.isEmpty()) return
        val edit = prefs.edit()
        for (name in old) {
            val to = NAMES.getValue(name)
            if (all[to] !is String) edit.putString(to, all[name] as String)
            edit.remove(name)
        }
        edit.apply()
    }
}
