// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

/** CLDR plural categories, with the quantity names of the Android `<plurals>` format. */
public enum class PluralCategory(
    public val quantity: String,
) {
    ZERO("zero"),
    ONE("one"),
    TWO("two"),
    FEW("few"),
    MANY("many"),
    OTHER("other"),
    ;

    public companion object {
        /** The category named by an `<item quantity="...">` attribute, or null for an unknown name. */
        public fun ofQuantity(quantity: String): PluralCategory? = entries.firstOrNull { it.quantity == quantity }
    }
}
