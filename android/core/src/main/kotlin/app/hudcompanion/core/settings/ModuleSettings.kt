// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

private val moduleName = Regex("modules\\.([a-z][a-z0-9-]{1,31})\\.([a-z][a-z0-9_]{0,31})")
private const val MAX_TEXT = 256

/** One setting a module declares in its manifest `settingsSchema`: the only shapes the phone can validate. */
public sealed interface ModuleField {
    /** On or off, off when unset. */
    public data object Toggle : ModuleField

    /** One of [values] (not empty), the first when unset. */
    public data class Choice(
        public val values: List<String>,
    ) : ModuleField

    /** A number from [min] to [max], [min] when unset; a number outside is clamped. */
    public data class Range(
        public val min: Int,
        public val max: Int,
    ) : ModuleField

    /** One line of 1 to 256 characters without control characters, empty when unset. */
    public data class Text(
        public val maxLength: Int,
    ) : ModuleField
}

/** The settings of one module by field name (`[a-z][a-z0-9_]{0,31}`); the key is `modules.<module id>.<field>`. */
public class ModuleSettingsSchema(
    public val fields: Map<String, ModuleField>,
)

/** The key `modules.<id>.<field>` when the module declares that field validly, else null (fail closed). */
internal fun moduleKey(
    name: String,
    schemas: (String) -> ModuleSettingsSchema?,
): SettingKey<*>? {
    val match = moduleName.matchEntire(name)
    val field = match?.let { schemas(it.groupValues[1])?.fields?.get(it.groupValues[2]) }
    return field?.let { codecOf(it) }?.let { SettingKey(name, it) }
}

private fun codecOf(field: ModuleField): SettingCodec<*>? =
    when (field) {
        ModuleField.Toggle -> {
            BoolCodec(false)
        }

        is ModuleField.Choice -> {
            if (field.values.isEmpty()) null else ChoiceCodec(field.values.associateWith { it }, field.values.first())
        }

        is ModuleField.Range -> {
            if (field.min <= field.max) IntRangeCodec(field.min..field.max, field.min) else null
        }

        is ModuleField.Text -> {
            if (field.maxLength in 1..MAX_TEXT) TextCodec(Regex("[^\\p{Cntrl}]{0,${field.maxLength}}"), "") else null
        }
    }
