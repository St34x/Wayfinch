// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import app.hudcompanion.core.settings.SetOutcome
import app.hudcompanion.core.settings.SettingKey
import app.hudcompanion.core.settings.SettingsStore

/**
 * What a [KitSettingRow] reads and writes: one phone setting ([ofKey]) or one live glasses value ([live]). After a
 * [write] that returned true, [read] returns the written value (a glasses value follows a write the gate let through).
 */
public interface SettingBinding<T> {
    /** The value now, or null while it is not known (the glasses have not reported yet): the row is disabled then. */
    public fun read(): T?

    /** Writes [value] at once; false when it was refused (the row then shows [read] again). */
    public fun write(value: T): Boolean

    /** Calls [onChange] (on any thread) after the value may have changed; close the result to stop. */
    public fun listen(onChange: () -> Unit): AutoCloseable

    public companion object {
        /** The phone setting [key] of [store]: always known, written at once (a clamped value counts as written). */
        public fun <T> ofKey(
            store: SettingsStore,
            key: SettingKey<T>,
        ): SettingBinding<T> = KeyBinding(store, key)

        /** A live value of the glasses: [read] (null until reported), [write] (false when refused), [listen]. */
        public fun <T> live(
            read: () -> T?,
            write: (T) -> Boolean,
            listen: (() -> Unit) -> AutoCloseable,
        ): SettingBinding<T> = LiveBinding(read, write, listen)
    }
}

private class KeyBinding<T>(
    private val store: SettingsStore,
    private val key: SettingKey<T>,
) : SettingBinding<T> {
    override fun read(): T = store.get(key)

    override fun write(value: T): Boolean = store.set(key, value) != SetOutcome.REFUSED

    override fun listen(onChange: () -> Unit): AutoCloseable = store.observe { if (it.name == key.name) onChange() }
}

private class LiveBinding<T>(
    private val reader: () -> T?,
    private val writer: (T) -> Boolean,
    private val listener: (() -> Unit) -> AutoCloseable,
) : SettingBinding<T> {
    override fun read(): T? = reader()

    override fun write(value: T): Boolean = writer(value)

    override fun listen(onChange: () -> Unit): AutoCloseable = listener(onChange)
}

/**
 * How a bound row looks and what a tap does, as data: a [Toggle] (trailing switch) or a [Value] (a value, read-only or
 * opening a chooser). [trailing] is what the row shows for the value read, [written]
 * what a tap writes (null: nothing), [opens] what a tap opens instead (null: nothing).
 */
public sealed class SettingRowForm<T> {
    internal abstract fun trailing(value: T?): RowTrailing

    internal abstract fun written(value: T): T?

    internal open val opens: (() -> Unit)? = null

    /** False only for the read-only [Value] form: the row is a fact, not a target. */
    internal open val isTarget: Boolean = true

    /** A [Boolean] setting as the 52 x 32 switch: the whole row toggles it. [summaryFor] words the state. */
    public class Toggle(
        private val summaryFor: ((Boolean) -> CharSequence)? = null,
    ) : SettingRowForm<Boolean>() {
        override fun trailing(value: Boolean?): RowTrailing = RowTrailing.Switch(value == true, summaryFor = summaryFor)

        override fun written(value: Boolean): Boolean = !value
    }

    /**
     * The value as [text] (`label` `muted`), then a chevron when the row opens something ([onOpen], the chooser is the
     * caller's). Without [onOpen] it is the read-only form: no chevron, no ripple, not a target.
     */
    public class Value<T>(
        private val text: (T) -> CharSequence,
        private val onOpen: (() -> Unit)? = null,
    ) : SettingRowForm<T>() {
        override val opens: (() -> Unit)? get() = onOpen

        override val isTarget: Boolean get() = onOpen != null

        override fun trailing(value: T?): RowTrailing =
            RowTrailing.Value(value?.let(text) ?: "", chevron = onOpen != null)

        override fun written(value: T): T? = null
    }
}

/** What a [KitSettingRow] shows: its [title] and optional [summary], the [form] and the [binding] it follows. */
public data class KitSettingRowSpec<T>(
    val title: CharSequence,
    val binding: SettingBinding<T>,
    val form: SettingRowForm<T>,
    val summary: CharSequence? = null,
)

/** The tap of a row of [form] over [binding]: nothing while the value is not known, else it opens or writes once. */
internal fun <T> SettingRowForm<T>.tap(binding: SettingBinding<T>) {
    val now = binding.read() ?: return
    val open = opens
    if (open != null) {
        open()
        return
    }
    written(now)?.let { binding.write(it) }
}

/**
 * One settings row bound to a setting (design settings sub-pages 3.1): a [ListRow] whose trailing follows the value of
 * its [SettingBinding] (a phone key or a live glasses value). A tap writes the setting at once through the binding
 * (switch: the other state; value: it opens what the caller gave, or nothing when read-only) and
 * the row then shows what the binding reads, so a refused write puts it back. The row follows later changes while it
 * is on screen, and is disabled (38 %, announced disabled) while the value is not known yet.
 */
public class KitSettingRow<T>(
    context: Context,
    style: KitStyle,
    private val spec: KitSettingRowSpec<T>,
) : ListRow(context, style, RowContent(spec.title, spec.summary, trailing = spec.form.trailing(spec.binding.read()))) {
    private var owner = true
    private var watch: AutoCloseable? = null

    init {
        // a read-only value row keeps ListRow's default: no click listener, so no ripple and no target
        if (spec.form.isTarget) setOnClickListener { tapped() } else isScreenReaderFocusable = true
        show()
    }

    /** Disables or enables the row for its owner; it also stays disabled while the value is not known. */
    override fun setEnabled(enabled: Boolean) {
        owner = enabled
        show()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        show()
        watch = spec.binding.listen { post { show() } }
    }

    override fun onDetachedFromWindow() {
        watch?.close()
        watch = null
        super.onDetachedFromWindow()
    }

    private fun tapped() {
        spec.form.tap(spec.binding)
        show()
    }

    /** Draws what the binding reads now: the checked state or the value text, and whether the row can be used. */
    private fun show() {
        val read = spec.binding.read()
        when (val trailing = spec.form.trailing(read)) {
            is RowTrailing.Switch -> checked = trailing.checked
            is RowTrailing.Value -> value = trailing.text
            else -> Unit
        }
        val usable = owner && read != null
        super.setEnabled(usable)
        alpha = if (usable) 1f else disabledAlpha()
    }
}
