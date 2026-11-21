// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.i18n

import android.app.LocaleManager
import android.content.Context
import android.text.format.DateFormat
import app.hudcompanion.R
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The phone's UI language: the per-app locale the user picked in system Settings, else the language the phone
 * resolved the app's resources to, i.e. the system language when a translation exists and English when none does
 * (the app language defaults to the phone's language). The tag goes to the HUD and to `hello.uiLocale`, so it is
 * always valid on the wire: no extensions, no pseudo-locale, never an undefined language, at most 35 bytes. Times
 * are formatted with `java.time` in the app locale with the pattern the platform gives for the system's 12 or
 * 24-hour setting.
 */
object UiLocale {
    private const val DEFAULT_TAG = "en"
    private const val MAX_TAG_LENGTH = 35

    /** The pattern of `hello.uiLocale` (`$defs/langTag` of protocol/envelope.schema.json, checked by a test). */
    private val wireTag = Regex("^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$")

    /** Android's pseudo-locales en-XA and ar-XB test the layout; their region is not part of a language. */
    private val pseudoRegions = setOf("XA", "XB")

    /**
     * BCP 47 tag of the first app locale, else of [resourceTag] (the `ui_locale_tag` string, which each values folder
     * sets to its own locale); [DEFAULT_TAG] when neither has a language.
     */
    fun tag(
        appLocales: List<Locale>,
        resourceTag: String = DEFAULT_TAG,
    ): String =
        appLocales.firstOrNull()?.let { wire(it) }
            ?: wire(Locale.forLanguageTag(resourceTag))
            ?: DEFAULT_TAG

    /** The wire form of [locale], or null when it has no language (`und`, `und-US`, `und-POSIX`). */
    private fun wire(locale: Locale): String? {
        val builder = Locale.Builder().setLanguageTag(locale.stripExtensions().toLanguageTag())
        val plain = builder.build()
        if (plain.language.isEmpty()) return null
        if (plain.country in pseudoRegions) builder.setRegion("")
        return listOf(builder.build().toLanguageTag(), plain.language).firstOrNull {
            it.length <= MAX_TAG_LENGTH && wireTag.matches(it)
        }
    }

    /** A no-break space that the platform puts before the day period is a plain space on the HUD font. */
    fun timeFormatter(
        locale: Locale,
        pattern: String,
    ): DateTimeFormatter = DateTimeFormatter.ofPattern(pattern.replace('\u202f', ' ').replace('\u00a0', ' '), locale)

    /** Adapter over the platform; the logic above is what the JVM tests cover. */
    fun current(context: Context): String {
        val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
        return tag((0 until locales.size()).map { locales[it] }, context.getString(R.string.ui_locale_tag))
    }

    fun is24Hour(context: Context): Boolean = DateFormat.is24HourFormat(context)

    /** The platform's best time pattern for [locale] and the system's 12 or 24-hour setting. */
    fun timeFormatter(
        context: Context,
        locale: Locale,
    ): DateTimeFormatter =
        timeFormatter(locale, DateFormat.getBestDateTimePattern(locale, if (is24Hour(context)) "Hm" else "hm"))
}
