// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A settings row is bound to a phone key or a live glasses value and writes it at once; Value is read-only. */
class SettingRowTest {
    private class MapStorage : SettingsStorage {
        val map = mutableMapOf<String, String>()

        override fun read(name: String): String? = map[name]

        override fun write(
            name: String,
            text: String,
        ) {
            map[name] = text
        }
    }

    private val storage = MapStorage()
    private val store = SettingsStore(storage, SettingsLog {})

    /** A live glasses value: [known] null until reported; [accept] false refuses every write. */
    private class Glasses<T>(
        var known: T?,
        var accept: Boolean = true,
    ) {
        val written = mutableListOf<T>()
        val listeners = mutableListOf<() -> Unit>()

        val binding: SettingBinding<T> =
            SettingBinding.live(
                read = { known },
                write = { value ->
                    written += value
                    if (accept) known = value
                    accept
                },
                listen = { onChange ->
                    listeners += onChange
                    AutoCloseable { listeners -= onChange }
                },
            )
    }

    @Test
    fun `a key binding reads the stored value and writes the key at once`() {
        val binding = SettingBinding.ofKey(store, SettingKeys.UNITS_METRIC)
        assertEquals(true, binding.read())
        assertTrue(binding.write(false))
        assertEquals("false", storage.map[SettingKeys.UNITS_METRIC.name])
        assertEquals(false, binding.read())
    }

    @Test
    fun `a key binding tells only the changes of its own key`() {
        val binding = SettingBinding.ofKey(store, SettingKeys.UNITS_METRIC)
        var told = 0
        val watch = binding.listen { told += 1 }
        store.set(SettingKeys.BRIGHTNESS_AUTO, false)
        assertEquals(0, told)
        binding.write(false)
        assertEquals(1, told)
        watch.close()
        binding.write(true)
        assertEquals(1, told)
    }

    @Test
    fun `a switch form shows the stored state and a tap writes the other one`() {
        val binding = SettingBinding.ofKey(store, SettingKeys.BRIGHTNESS_AUTO)
        val form = SettingRowForm.Toggle()
        assertEquals(RowTrailing.Switch(checked = true), form.trailing(binding.read()))
        form.tap(binding)
        assertEquals("false", storage.map[SettingKeys.BRIGHTNESS_AUTO.name])
        assertEquals(RowTrailing.Switch(checked = false), form.trailing(binding.read()))
        form.tap(binding)
        assertEquals("true", storage.map[SettingKeys.BRIGHTNESS_AUTO.name])
    }

    @Test
    fun `a value form without an opener is read only with no chevron and no target`() {
        val form = SettingRowForm.Value<Int>({ "$it s" })
        assertEquals(RowTrailing.Value("8 s", chevron = false), form.trailing(8))
        assertFalse(form.trailing(8).showsChevron())
        assertFalse(form.isTarget)
        assertNull(form.opens)
        val binding = SettingBinding.ofKey(store, SettingKeys.VOICE_REPLY_HOLD_S)
        form.tap(binding)
        assertTrue(storage.map.isEmpty(), "a read-only row wrote ${storage.map}")
    }

    @Test
    fun `a value form with an opener draws a chevron, is a target and opens instead of writing`() {
        var opened = 0
        val form = SettingRowForm.Value<Int>({ "$it s" }, onOpen = { opened += 1 })
        assertEquals(RowTrailing.Value("8 s", chevron = true), form.trailing(8))
        assertTrue(form.trailing(8).showsChevron())
        assertTrue(form.isTarget)
        form.tap(SettingBinding.ofKey(store, SettingKeys.VOICE_REPLY_HOLD_S))
        assertEquals(1, opened)
        assertTrue(storage.map.isEmpty(), "an opening row wrote ${storage.map}")
    }

    @Test
    fun `a number key shows its value as the form words it and the binding writes it clamped`() {
        val binding = SettingBinding.ofKey(store, SettingKeys.VOICE_REPLY_HOLD_S)
        val form = SettingRowForm.Value<Int>({ "$it s" })
        assertEquals(RowTrailing.Value("8 s"), form.trailing(binding.read()))
        assertTrue(binding.write(30))
        assertEquals(RowTrailing.Value("30 s"), form.trailing(binding.read()))
    }

    @Test
    fun `a glasses value is written through the binding and a refused write leaves the value as it was`() {
        val glasses = Glasses(known = false)
        val form = SettingRowForm.Toggle()
        form.tap(glasses.binding)
        assertEquals(listOf(true), glasses.written)
        assertEquals(true, glasses.binding.read())
        glasses.accept = false
        form.tap(glasses.binding)
        assertEquals(listOf(true, false), glasses.written)
        assertEquals(RowTrailing.Switch(checked = true), form.trailing(glasses.binding.read()))
    }

    @Test
    fun `a glasses value that was not read yet shows nothing on and writes nothing`() {
        val glasses = Glasses<Boolean>(known = null)
        assertNull(glasses.binding.read())
        assertEquals(RowTrailing.Switch(checked = false), SettingRowForm.Toggle().trailing(null))
        assertEquals(RowTrailing.Value(""), SettingRowForm.Value<Int>({ "$it" }).trailing(null))
        SettingRowForm.Toggle().tap(glasses.binding)
        assertTrue(glasses.written.isEmpty(), "wrote ${glasses.written} before the glasses reported")
        var opened = 0
        val unread = Glasses<Int>(known = null)
        SettingRowForm.Value<Int>({ "$it" }, onOpen = { opened += 1 }).tap(unread.binding)
        assertEquals(0, opened)
    }

    @Test
    fun `a live binding hands its listener on and the listener can be closed`() {
        val glasses = Glasses(known = 1)
        var told = 0
        val watch = glasses.binding.listen { told += 1 }
        glasses.listeners.forEach { it() }
        assertEquals(1, told)
        watch.close()
        assertTrue(glasses.listeners.isEmpty())
    }
}
