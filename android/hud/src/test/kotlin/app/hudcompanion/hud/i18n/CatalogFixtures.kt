// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import org.opentest4j.AssertionFailedError

// Test helpers of the catalog tests. '§' stands for '$' so that a Kotlin raw string can hold a positional placeholder.

/** A catalog of [locale] built from the `<resources>` [body], reading missing ids from the shipped `en`. */
internal fun plantedCatalog(
    locale: String,
    body: String,
): HudCatalog {
    val loader = HudCatalog::class.java.classLoader
    return HudCatalog.fromXml(locale, "<resources>${body.replace('§', '$')}</resources>", loader)
}

/** The `seconds` plural with the given `one` and `other` texts. */
internal fun secondsXml(
    one: String,
    other: String,
): String = """<plurals name="seconds"><item quantity="one">$one</item><item quantity="other">$other</item></plurals>"""

/** The gate a shipped or test locale must pass: fails with every finding of [HudParity]. */
internal fun assertParity(
    base: HudCatalog,
    other: HudCatalog,
) {
    val issues = HudParity.issues(base, other)
    if (issues.isNotEmpty()) throw AssertionFailedError("parity of ${other.locale}:\n" + issues.joinToString("\n"))
}
