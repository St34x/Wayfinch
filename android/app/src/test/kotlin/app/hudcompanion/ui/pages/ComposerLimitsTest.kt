// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The composer's three settings as the layout reads them (COMPOSER-EXPAND, spec section 4). */
class ComposerLimitsTest {
    private class MemoryStorage : SettingsStorage {
        private val values = mutableMapOf<String, String>()

        override fun read(name: String): String? = values[name]

        override fun write(
            name: String,
            text: String,
        ) {
            values[name] = text
        }
    }

    private val store = SettingsStore(MemoryStorage(), SettingsLog {})

    @Test
    fun `nothing stored reads 6 lines, 50 percent and the editor on`() {
        val now = ComposerLimits.read(store)
        assertEquals(6, now.maxLines)
        assertEquals(50, now.maxShare)
        assertEquals(true, now.expand)
    }

    @Test
    fun `a change in the settings is read at the next pass without a restart`() {
        store.set(SettingKeys.UI_COMPOSER_MAX_LINES, 4)
        store.set(SettingKeys.UI_COMPOSER_MAX_SHARE, 0)
        store.set(SettingKeys.UI_COMPOSER_EXPAND, false)
        val now = ComposerLimits.read(store)
        assertEquals(4, now.maxLines)
        assertEquals(0, now.maxShare)
        assertEquals(false, now.expand)
        store.set(SettingKeys.UI_COMPOSER_MAX_LINES, 0)
        assertEquals(0, ComposerLimits.read(store).maxLines, "0 = no line cap, an allowed value")
    }
}
