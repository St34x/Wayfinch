// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.shell.kit.KitSettingRow
import app.hudcompanion.shell.kit.KitSettingRowSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.shell.kit.SettingBinding
import app.hudcompanion.shell.kit.SettingRowForm
import app.hudcompanion.shell.kit.SettingsSection
import org.junit.After
import org.junit.Rule
import org.junit.rules.RuleChain

internal class MapStorage : SettingsStorage {
    val map = mutableMapOf<String, String>()

    override fun read(name: String): String? = map[name]

    override fun write(
        name: String,
        text: String,
    ) {
        map[name] = text
    }
}

/** A live glasses value: [known] null until the glasses report; [accept] false makes the gate refuse a write. */
internal class Glasses<T>(
    var known: T?,
    var accept: Boolean = true,
) {
    var writes = 0
    private val listeners = mutableListOf<() -> Unit>()
    val binding: SettingBinding<T> =
        SettingBinding.live(
            read = { known },
            write = { value ->
                writes += 1
                if (accept) known = value
                accept
            },
            listen = { onChange ->
                listeners += onChange
                AutoCloseable { listeners -= onChange }
            },
        )

    fun report(value: T) {
        known = value
        listeners.toList().forEach { it() }
    }
}

/**
 * What the two catalog classes of the settings elements share (the measuring and tapping class and the shooting
 * class): the display and kit rig, a store over a map, and the three pages the design describes: `elements` (the card
 * of the shared elements E1), `weather` (F6) and `background` (F7).
 */
@Suppress("UnnecessaryAbstractClass") // reason: the fixtures of two instrumented classes, apart for the size limit
abstract class KitSettingRowsFixture {
    internal val display = DisplayRig()
    internal val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    internal val pages = KitPages(rig)
    internal val harness = ScreenConformance()
    private val nightBefore = display.shell("cmd uimode night").trim()

    internal val storage = MapStorage()
    private val store = SettingsStore(storage, SettingsLog {})
    internal var opened = 0

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun autoRow(
        activity: Activity,
        style: KitStyle,
        title: String,
    ): KitSettingRow<Boolean> =
        KitSettingRow(
            activity,
            style,
            KitSettingRowSpec(title, SettingBinding.ofKey(store, SettingKeys.BRIGHTNESS_AUTO), SettingRowForm.Toggle()),
        )

    internal fun intRow(
        activity: Activity,
        style: KitStyle,
        title: String,
        glasses: Glasses<Int>,
    ): KitSettingRow<Int> =
        KitSettingRow(
            activity,
            style,
            KitSettingRowSpec(title, glasses.binding, SettingRowForm.Value({ "$it s" }, onOpen = { opened += 1 })),
        )

    private fun plain(
        activity: Activity,
        style: KitStyle,
        title: String,
    ): ListRow =
        ListRow(activity, style, RowContent(title, trailing = RowTrailing.Chevron)).apply { setOnClickListener { } }

    /** The card of the design's shared elements E1: chevron, value + chevron, switch, read-only value. */
    internal fun elements(
        activity: Activity,
        style: KitStyle,
    ): PageFrame {
        store.set(SettingKeys.VOICE_REPLY_HOLD_S, 5)
        val version = SettingBinding.live({ "1.0 (5336)" }, { false }, { AutoCloseable {} })
        val rows =
            listOf(
                plain(activity, style, "Display"),
                KitSettingRow(
                    activity,
                    style,
                    KitSettingRowSpec(
                        "Display time",
                        SettingBinding.ofKey(store, SettingKeys.VOICE_REPLY_HOLD_S),
                        SettingRowForm.Value({ "${it}s" }, onOpen = { opened += 1 }),
                    ),
                ),
                autoRow(activity, style, "Auto display"),
                KitSettingRow(
                    activity,
                    style,
                    KitSettingRowSpec("Software version", version, SettingRowForm.Value({ it })),
                ),
            )
        val frame = PageFrame(activity, style, "Shared elements", null)
        frame.addSettings(listOf(SettingsSection(rows)))
        return frame
    }

    /** Weather (F6): a header, a card of two rows and a footer line (the units card waits for the check trailing). */
    internal fun weather(
        activity: Activity,
        style: KitStyle,
    ): PageFrame {
        val location =
            ListRow(
                activity,
                style,
                RowContent(
                    "Weather location",
                    "Coarse location for the forecast",
                    trailing = RowTrailing.Value("Allowed", chevron = true),
                ),
            ).apply { setOnClickListener { } }
        val refresh = Glasses(30)
        val every =
            KitSettingRow(
                activity,
                style,
                KitSettingRowSpec(
                    "Refresh every",
                    refresh.binding,
                    SettingRowForm.Value({ "$it min" }, onOpen = { opened += 1 }),
                ),
            )
        val frame = PageFrame(activity, style, "Weather and units", {})
        frame.addSettings(
            listOf(
                SettingsSection(listOf(location, every), header = "Weather", footer = "Weather data by Open-Meteo.com"),
            ),
        )
        return frame
    }

    /** Background (F7): a card with no header and a footer line, then a headed card with its footer. */
    internal fun background(
        activity: Activity,
        style: KitStyle,
    ): PageFrame {
        val badge =
            KitSettingRow(
                activity,
                style,
                KitSettingRowSpec(
                    "App icon badge",
                    SettingBinding.ofKey(store, SettingKeys.APP_ICON_BADGE),
                    SettingRowForm.Toggle(),
                ),
            )
        val frame = PageFrame(activity, style, "Background", {})
        frame.addSettings(
            listOf(
                SettingsSection(
                    listOf(badge),
                    footer = "The dot on the app icon comes from the link notification; the notification itself stays.",
                ),
                SettingsSection(
                    listOf(intRow(activity, style, "Connect attempt limit", Glasses(40))),
                    header = "Link",
                    footer =
                        "A glasses connect that takes longer is dropped and the next try starts. " +
                            "No limit = waits as long as it takes.",
                ),
            ),
        )
        return frame
    }
}
