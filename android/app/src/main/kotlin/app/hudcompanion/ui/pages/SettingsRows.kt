// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import app.hudcompanion.core.settings.SettingKey
import app.hudcompanion.shell.kit.KitSettingRow
import app.hudcompanion.shell.kit.KitSettingRowSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.shell.kit.SettingBinding
import app.hudcompanion.shell.kit.SettingRowForm

/** A chevron row (no icon, design settings sub-pages 3.1 T1): the whole row is the target, a tap runs [onTap]. */
internal fun chevronRow(
    context: Context,
    style: KitStyle,
    title: CharSequence,
    onTap: () -> Unit,
): ListRow {
    val row = ListRow(context, style, RowContent(title, trailing = RowTrailing.Chevron))
    return row.also { it.setOnClickListener { onTap() } }
}

/** A switch row on the Boolean setting [key] of [settingsStore] (T3: the summary says On or Off), written at once. */
internal fun keySwitchRow(
    context: Context,
    style: KitStyle,
    key: SettingKey<Boolean>,
    title: CharSequence,
): ListRow = switchRow(context, style, title, SettingBinding.ofKey(settingsStore(context), key))

/** A switch row on any Boolean [binding]: a phone key, or a live glasses value. */
internal fun switchRow(
    context: Context,
    style: KitStyle,
    title: CharSequence,
    binding: SettingBinding<Boolean>,
): ListRow = KitSettingRow(context, style, KitSettingRowSpec(title, binding, SettingRowForm.Toggle()))

/** [this] with [after] run once a write has gone through (a key whose change must reach something else). */
internal fun <T> SettingBinding<T>.afterWrite(after: () -> Unit): SettingBinding<T> =
    SettingBinding.live(
        read = this::read,
        write = { value -> write(value).also { written -> if (written) after() } },
        listen = this::listen,
    )

/** A value that never changes (the app's version): [read] gives it, nothing is written, nothing to listen to. */
internal fun <T> fixedBinding(value: T): SettingBinding<T> =
    SettingBinding.live(read = { value }, write = { false }, listen = { AutoCloseable { } })
