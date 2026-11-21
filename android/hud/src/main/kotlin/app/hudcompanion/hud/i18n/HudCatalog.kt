// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import java.util.IllegalFormatException
import java.util.Locale

/** A catalog is malformed, a resource is missing, or a message id or its arguments are wrong. */
public class HudCatalogException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/** The entries of one language, [language] being the key of its plural rule. */
internal class Layer(
    val language: String,
    val entries: Map<String, HudEntry>,
)

/**
 * The HUD chrome strings of one locale. Catalogs are Android-format XML on the classpath:
 * `i18n/values/strings_hud.xml` (English, the source and the fallback) and `i18n/values-<lang>/strings_hud.xml`.
 * An id missing in the locale reads from `en`, with the plural rule of `en`. A locale is its language (`ru-RU` loads
 * `ru`); a language with no catalog or no [PluralRules] row loads as `en`, so [locale] tells what was loaded.
 *
 * Arguments follow `java.util.Formatter` with the Android positional form (`%1$s`, `%1$d`), formatted with
 * `Locale.ROOT`; a literal percent sign is `%%`. [get] and [plural] throw [HudCatalogException] for an unknown id,
 * the wrong kind of id or bad arguments, so a wrong id is a test failure and not a blank line on the lens.
 * [HudParity] is the check that a translation covers `en`. The XML is read from the classpath: on Android the Java
 * resources of the module jar are packaged with the app, so the same code runs there.
 */
public class HudCatalog internal constructor(
    public val locale: String,
    internal val own: Layer,
    private val fallback: Layer,
) {
    private class Found(
        val language: String,
        val entry: HudEntry,
    )

    /** The text of [id] with [args] filled in (`%1$s` is the first). */
    public fun get(
        id: String,
        vararg args: Any,
    ): String {
        val text =
            (find(id).entry as? HudEntry.Text)?.value
                ?: throw HudCatalogException("'$id' is a plural entry, read it with plural()")
        return format(id, text, args)
    }

    /** The text of [msg] with [args] filled in. */
    public fun get(
        msg: HudMsg,
        vararg args: Any,
    ): String = get(msg.id, *args)

    /** The plural form of [id] for [n]; [n] is the first argument (`%1$d`), [args] follow as `%2$s` and so on. */
    public fun plural(
        id: String,
        n: Int,
        vararg args: Any,
    ): String {
        val found = find(id)
        val forms =
            (found.entry as? HudEntry.Plural)?.forms
                ?: throw HudCatalogException("'$id' is a plain string, read it with get()")
        val category = PluralRules.select(found.language, n) ?: PluralCategory.OTHER
        val form = forms[category] ?: forms.getValue(PluralCategory.OTHER)
        return format(id, form, arrayOf<Any>(n, *args))
    }

    /** The plural form of [msg] for [n]. */
    public fun plural(
        msg: HudMsg,
        n: Int,
        vararg args: Any,
    ): String = plural(msg.id, n, *args)

    /** The ids this locale defines itself (without the ones it would read from `en`). */
    public fun ids(): Set<String> = own.entries.keys

    private fun find(id: String): Found {
        val mine = own.entries[id]
        if (mine != null) return Found(own.language, mine)
        val source = fallback.entries[id] ?: throw HudCatalogException("unknown HUD message id '$id'")
        return Found(fallback.language, source)
    }

    @Suppress("SpreadOperator") // one copy of a short array per formatted string: a few strings per second at most
    private fun format(
        id: String,
        text: String,
        args: Array<out Any>,
    ): String =
        try {
            text.format(Locale.ROOT, *args)
        } catch (e: IllegalFormatException) {
            throw HudCatalogException("'$id' (\"$text\") does not match its ${args.size} argument(s): ${e.message}", e)
        }

    public companion object {
        /** The source language and the fallback of every other catalog. */
        public const val DEFAULT_LOCALE: String = "en"

        private fun path(language: String): String =
            if (language == DEFAULT_LOCALE) "i18n/values/strings_hud.xml" else "i18n/values-$language/strings_hud.xml"

        private fun layer(
            language: String,
            loader: ClassLoader,
        ): Layer? {
            val path = path(language)
            val stream = loader.getResourceAsStream(path) ?: return null
            return Layer(language, StringsXml.parse(path, stream))
        }

        private fun english(loader: ClassLoader): Layer =
            layer(DEFAULT_LOCALE, loader) ?: throw HudCatalogException("missing resource ${path(DEFAULT_LOCALE)}")

        /** The catalog of [locale] (a BCP 47 tag; its language counts) from [loader]; `en` when none is shipped. */
        public fun load(
            locale: String,
            loader: ClassLoader = HudCatalog::class.java.classLoader,
        ): HudCatalog {
            val english = english(loader)
            val language = PluralRules.language(locale)
            val translated = PluralRules.supports(language) && language != DEFAULT_LOCALE
            val own = if (translated) layer(language, loader) else null
            return if (own == null) HudCatalog(DEFAULT_LOCALE, english, english) else HudCatalog(language, own, english)
        }

        /** A catalog of [locale] from XML text, falling back to the shipped `en`; for tests of planted catalogs. */
        internal fun fromXml(
            locale: String,
            xml: String,
            loader: ClassLoader,
        ): HudCatalog {
            val language = PluralRules.language(locale)
            val own = Layer(language, StringsXml.parse("<$language>", xml.byteInputStream()))
            return HudCatalog(language, own, english(loader))
        }
    }
}
