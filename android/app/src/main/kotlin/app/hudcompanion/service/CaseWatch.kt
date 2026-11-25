// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.glasses.port.CaseInfo
import app.hudcompanion.glasses.port.GlassesEvent
import app.hudcompanion.state.GlassesFacts
import app.hudcompanion.state.GlassesMirrorInput
import app.hudcompanion.state.GlassesMirrorProcess

/**
 * The glasses' case facts from the port's events. A [CaseInfo] (the `0x81` caseInfo push) sets in case and the case's
 * own charge (its soc, kept only while the push says docked) and feeds the mirror's `InCase` input; a battery event
 * sets the glasses' own charging flag (settings field 13) and feeds the mirror's `Battery` input; a link drop makes in
 * case and the case level unknown again (the case pushes only on a change, so the next link has to report it before
 * the words come back). Every change goes to [report] BEFORE the mirror input, so a Home redraw on the mirror reads
 * the new reading: the link notification's reading, which the notification ([caseText]), Home's C line (`HomeFeed`)
 * and the glasses state's facts (`GlassesFactsReader`) read. Main thread (the port's collector).
 */
internal class CaseWatch(
    private val report: (inCase: Boolean?, charging: Boolean, caseLevel: Int?) -> Unit = NOTIFICATION,
    private val mirror: (GlassesMirrorInput) -> Unit = GlassesMirrorProcess.holder::apply,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var inCase: Boolean? = null
    private var charging = false
    private var caseLevel: Int? = null

    fun onEvent(event: GlassesEvent) {
        val input =
            when (event) {
                is CaseInfo -> {
                    inCase = event.inCase
                    caseLevel = event.caseBattery?.takeIf { event.inCase }
                    GlassesMirrorInput.InCase(event.inCase, now())
                }

                is GlassesEvent.Battery -> {
                    charging = event.charging
                    GlassesMirrorInput.Battery(event.level, event.charging, now())
                }

                GlassesEvent.LinkDown -> {
                    inCase = null
                    caseLevel = null
                    null
                }

                else -> {
                    return
                }
            }
        report(inCase, charging, caseLevel)
        input?.let(mirror)
    }

    companion object {
        /** The production [report]: the link notification's reading keeps everything else it holds. */
        private val NOTIFICATION: (Boolean?, Boolean, Int?) -> Unit =
            { inCase, charging, caseLevel ->
                LinkBattery.report(
                    LinkBattery.reading.copy(inCase = inCase, charging = charging, caseLevel = caseLevel),
                )
            }
    }
}

/** The facts with in case and the glasses' charging flag of [reading] (the link notification's, from [CaseWatch]). */
internal fun GlassesFacts.withCase(reading: LinkBattery.Reading): GlassesFacts =
    copy(charging = reading.charging, inCase = reading.inCase)

/**
 * The glasses' own reported charging flag (settings field 13) for Home's battery pill: the mirror's [mirror]
 * when it has one, else the link service's [reading] (the same fallback Home's level takes). Never a fixed false.
 */
internal fun glassesCharging(
    mirror: Boolean?,
    reading: LinkBattery.Reading,
): Boolean = mirror ?: reading.charging

/**
 * The in-case words of the notification, as resources (the levels as number placeholders only). [levelsAt] and
 * [caseAt] put the case's own charge after the words (`In case · G 87% · C 24%`, `In case · C 24%`); null = no C
 * words, the glasses level alone as before.
 */
@Suppress("LongParameterList") // reason: the two C words after the four In case words of one resource set
internal class CaseFormats(
    val chargingAt: (Int) -> String,
    val levelAt: (Int) -> String,
    val chargingOnly: String,
    val inCaseOnly: String,
    val levelsAt: ((String, Int, Int) -> String)? = null,
    val caseAt: ((String, Int) -> String)? = null,
) {
    companion object {
        fun of(context: Context) =
            CaseFormats(
                { context.getString(R.string.app_link_glasses_in_case_charging_level, it) },
                { context.getString(R.string.app_link_glasses_in_case_level, it) },
                context.getString(R.string.app_link_glasses_in_case_charging),
                context.getString(R.string.app_link_glasses_in_case),
                { words, g, c -> context.getString(R.string.app_link_glasses_in_case_levels, words, g, c) },
                { words, c -> context.getString(R.string.app_link_glasses_in_case_case_level, words, c) },
            )
    }
}

/**
 * The notification text while the glasses sit in the case on a live link (the glasses word is Connected, so the user
 * wants the glasses): with the case's own charge known `In case · G 87% · C 24%` (`In case · charging · ...` while
 * charging, `In case · C 24%` with no glasses level); without it `In case · charging 80%`, `In case · 100%`, and with
 * no known level `In case · charging` or `In case`. Null otherwise, and the link words ([linkText]) stay. The glasses
 * level is the glasses' own (settings field 12, [LinkBattery.Reading.g2]), charging the glasses' own (field 13), the
 * case level the last caseInfo's soc ([LinkBattery.Reading.caseLevel]). Pure.
 */
internal fun caseText(
    formats: CaseFormats,
    reading: LinkBattery.Reading,
): String? {
    if (reading.inCase != true || reading.glasses?.word != GlassesWord.CONNECTED) return null
    val level = reading.g2.level()
    val words = if (reading.charging) formats.chargingOnly else formats.inCaseOnly
    val withCase = reading.caseLevel.level()?.let { caseWords(formats, words, level, it) }
    return when {
        withCase != null -> withCase
        level == null -> words
        reading.charging -> formats.chargingAt(level)
        else -> formats.levelAt(level)
    }
}

/** The In case [words] with the case's own charge [case] after them, the glasses [level] first when known. */
private fun caseWords(
    formats: CaseFormats,
    words: String,
    level: Int?,
    case: Int,
): String? = if (level != null) formats.levelsAt?.invoke(words, level, case) else formats.caseAt?.invoke(words, case)
