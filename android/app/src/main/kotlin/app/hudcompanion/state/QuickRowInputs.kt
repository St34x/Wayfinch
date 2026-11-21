// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.gate.FrameGuard
import app.hudcompanion.glasses.port.GlassesSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private const val SETTINGS_SERVICE = 0x09
private const val RECEIVE_INFO = 1

/**
 * Whether the frame gate lets setting writes through (T1.419): command 1 (`DEVICE_RECEIVE_INFO`: brightness, height,
 * depth, head-up, silent mode) is in the row of service 0x09 of [table]. It reads the public table; since T1.462 the
 * row is there (payload-checked by the gate's settings row), so the tiles are enabled while the glasses are connected.
 */
internal object GlassesSettingsGate {
    fun open(table: Map<Int, Set<Int>> = FrameGuard.ALLOWED): Boolean =
        RECEIVE_INFO in table[SETTINGS_SERVICE].orEmpty()
}

/** What the three quick-row tiles show or toggle: the glasses [level] 1..100, [auto], [paused] and [gateOpen]. */
internal data class QuickRowState(
    val level: Int,
    val auto: Boolean,
    val paused: Boolean,
    val gateOpen: Boolean,
)

/**
 * The inputs of the Home quick row (T1.419, v1 cut of T1.271) as one [state] flow over the settings keys
 * `display.brightness`, `display.brightness_auto` and `hud.paused`, plus the gate of [table]. T1.462: what the glasses
 * reported ([glasses]: level, auto, silent mode) wins over the stored value, so the tiles show the glasses' real
 * state; the store keeps the last value the user set. [setLevel], [setAuto] and [setSilent] write the glasses through
 * [GlassesControls.port] and store the value only when every frame passed the gate; a refused write stores nothing,
 * so the next render shows the real state again. [setPaused] writes the store only. [onChange] runs after a store
 * change or a new glasses report. [close] stops following both.
 */
internal class QuickRowInputs(
    private val store: SettingsStore,
    private val table: Map<Int, Set<Int>> = FrameGuard.ALLOWED,
    private val glasses: () -> GlassesSettings = { GlassesControls.state },
) : AutoCloseable {
    private val flow = MutableStateFlow(read())
    var onChange: (() -> Unit)? = null
    private val watch = store.observe { changed() }.let { stored -> both(stored, GlassesControls.listen { changed() }) }

    val state: StateFlow<QuickRowState> get() = flow

    fun setPaused(paused: Boolean) {
        store.set(SettingKeys.HUD_PAUSED, paused)
    }

    /** The slider's [slider] 1..100 as a manual level (auto 0, then the level); true when both frames passed. */
    fun setLevel(slider: Int): Boolean {
        val level = BrightnessScale.toGlasses(slider, store.get(SettingKeys.BRIGHTNESS_MAX))
        val sent = GlassesControls.port?.setBrightness(level) ?: false
        GlassesControls.log(GlassesControls.settingsLine(level, auto = false, sent = sent))
        if (sent) {
            store.set(SettingKeys.BRIGHTNESS_AUTO, false)
            store.set(SettingKeys.BRIGHTNESS, slider)
            GlassesControls.follow(GlassesSettings(level = level, auto = false))
        }
        return sent
    }

    /** Auto brightness [on] or off (the auto frame alone; the glasses keep their level); true when it passed. */
    fun setAuto(on: Boolean): Boolean {
        val sent = GlassesControls.port?.setAutoBrightness(on) ?: false
        val kept = BrightnessScale.toGlasses(flow.value.level, store.get(SettingKeys.BRIGHTNESS_MAX))
        GlassesControls.log(GlassesControls.settingsLine(kept, auto = on, sent = sent))
        if (sent) {
            store.set(SettingKeys.BRIGHTNESS_AUTO, on)
            GlassesControls.follow(GlassesSettings(auto = on))
        }
        return sent
    }

    /** The firmware's silent mode [on] or off; the store's `hud.paused` follows only when the frame passed. */
    fun setSilent(on: Boolean): Boolean {
        val sent = GlassesControls.port?.setSilent(on) ?: false
        GlassesControls.log("settings: set silent=$on ${if (sent) "sent" else "refused"}")
        if (sent) {
            setPaused(on)
            GlassesControls.follow(GlassesSettings(silent = on))
        }
        return sent
    }

    override fun close() = watch.close()

    private fun both(
        first: AutoCloseable,
        second: AutoCloseable,
    ) = AutoCloseable {
        first.close()
        second.close()
    }

    private fun changed() {
        flow.value = read()
        onChange?.invoke()
    }

    private fun read(): QuickRowState {
        val reported = glasses()
        val max = store.get(SettingKeys.BRIGHTNESS_MAX)
        return QuickRowState(
            level = reported.level?.let { BrightnessScale.toSlider(it, max) } ?: store.get(SettingKeys.BRIGHTNESS),
            auto = reported.auto ?: store.get(SettingKeys.BRIGHTNESS_AUTO),
            paused = reported.silent ?: store.get(SettingKeys.HUD_PAUSED),
            gateOpen = GlassesSettingsGate.open(table),
        )
    }
}
