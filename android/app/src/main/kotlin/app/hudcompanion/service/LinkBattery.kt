// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context
import app.hudcompanion.R

/** The format strings of the notification text, as resources with number placeholders (T1.345). */
internal class BatteryFormats(
    val g2: (Int) -> String,
    val g2Unknown: String,
    val r1: (Int) -> String,
    val r1Unknown: String,
) {
    companion object {
        fun of(context: Context) =
            BatteryFormats(
                { context.getString(R.string.app_link_battery_g2, it) },
                context.getString(R.string.app_link_battery_g2_unknown),
                { context.getString(R.string.app_link_battery_r1, it) },
                context.getString(R.string.app_link_battery_r1_unknown),
            )
    }
}

/** A level is known only inside 0..100; anything else is "unknown" and shows as `—` (also read by [caseText]). */
internal fun Int?.level(): Int? = this?.takeIf { it in 0..MAX_PERCENT }

private const val MAX_PERCENT = 100

/**
 * The notification text: `G2: 100%`, with ` R1: 58%` only while a ring is paired (none in v1), `—` for an unknown
 * level. A pure function of two `Int?` values: no other text can reach the notification (SAT-PL-81).
 */
internal fun batteryText(
    formats: BatteryFormats,
    g2: Int?,
    r1: Int?,
    ringPaired: Boolean = false,
): String {
    val glasses = g2.level()?.let(formats.g2) ?: formats.g2Unknown
    val ring = r1.level()?.let(formats.r1) ?: formats.r1Unknown
    return if (ringPaired) "$glasses $ring" else glasses
}

/**
 * What the link notification shows: whether the glasses are connected and their battery levels. Reported by the
 * glasses side ([report]); until the battery source lands (T1.357) the levels are unknown. The one [LinkService]
 * listens and posts through [NotificationLimiter].
 */
internal object LinkBattery {
    /**
     * [glasses]: spec B-22, the glasses link state while the user wants the glasses ([glassesReading]); else null.
     * [inCase]: the last caseInfo of this link said docked (null = not known: none yet, or the link went down);
     * [charging]: the glasses' own charging flag (settings field 13); [caseLevel]: the case's own charge 0..100 from
     * the last caseInfo while it said docked (null = not known: none yet, no soc in it, out of the case, or the link
     * went down). All from [CaseWatch].
     */
    data class Reading(
        val connected: Boolean = false,
        val g2: Int? = null,
        val r1: Int? = null,
        val glasses: GlassesStatus? = null,
        val inCase: Boolean? = null,
        val charging: Boolean = false,
        val caseLevel: Int? = null,
    )

    @Volatile
    var reading = Reading()
        private set

    @Volatile
    private var listener: Pair<Any, () -> Unit>? = null

    fun report(now: Reading) {
        reading = now
        textLog?.let { log -> runCatching { log.seen(now) } }
        listener?.second?.invoke()
    }

    /** The glasses log of the shade text ([NotifyTextLog]); null until the glasses owner is built (and in tests). */
    @Volatile
    var textLog: NotifyTextLog? = null

    /** The one service instance that posts; a later instance replaces it, an older one's [release] leaves it. */
    fun listen(
        owner: Any,
        changed: () -> Unit,
    ) {
        listener = owner to changed
    }

    fun release(owner: Any) {
        if (listener?.first === owner) listener = null
    }
}

/**
 * The notification text of a reading: [linkText] (the In case words while docked on a live link, else the glasses
 * state and [batteryText]; no ring in v1).
 */
internal fun LinkBattery.Reading.text(context: Context): String = linkText(LinkFormats.of(context), this)

/**
 * One line per change of the link notification's text, `notify: text=<text>` through [log] (the glasses log, so the
 * export shows what the shade said and when). The text is [linkText] of the reading: resource words and numbers only,
 * no address, name or message text (SAT-PL-81). A reading whose text did not change writes nothing.
 */
internal class NotifyTextLog(
    private val text: (LinkBattery.Reading) -> String,
    private val log: (String) -> Unit,
) {
    private var last: String? = null

    @Synchronized
    fun seen(reading: LinkBattery.Reading) {
        val now = text(reading)
        if (now == last) return
        last = now
        log("notify: text=$now")
    }
}

/** What makes the limiter post at once (spec B-22): a change of the link state, not of a battery level. */
internal val LinkBattery.Reading.linkState: Any
    get() = connected to glasses
