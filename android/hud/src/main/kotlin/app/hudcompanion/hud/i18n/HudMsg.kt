// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import java.time.DayOfWeek

/**
 * Ids of the HUD chrome strings in `i18n/values/strings_hud.xml`. Composer code names these ids and never a literal;
 * `HudCatalogTest` checks that every id exists in `en` with the right kind and that `en` has no other id. [plural]
 * marks an id that is a `<plurals>` entry (read it with `HudCatalog.plural`). The first screens' glasses strings are
 * here (weekdays, the empty to-do card, the alarm and due lines, the empty value); other screens add their ids with
 * them.
 */
public enum class HudMsg(
    public val id: String,
    public val plural: Boolean = false,
) {
    WEEKDAY_MON("weekday_mon"),
    WEEKDAY_TUE("weekday_tue"),
    WEEKDAY_WED("weekday_wed"),
    WEEKDAY_THU("weekday_thu"),
    WEEKDAY_FRI("weekday_fri"),
    WEEKDAY_SAT("weekday_sat"),
    WEEKDAY_SUN("weekday_sun"),
    NO_TASKS("no_tasks"),
    ADD_TASKS_IN_APP("add_tasks_in_app"),
    ALARM("alarm"),
    DUE_TOMORROW("due_tomorrow"),
    NO_VALUE("no_value"),
    SECONDS("seconds", plural = true),
    ;

    public companion object {
        /** The short weekday name id of [day]. */
        public fun weekday(day: DayOfWeek): HudMsg =
            when (day) {
                DayOfWeek.MONDAY -> WEEKDAY_MON
                DayOfWeek.TUESDAY -> WEEKDAY_TUE
                DayOfWeek.WEDNESDAY -> WEEKDAY_WED
                DayOfWeek.THURSDAY -> WEEKDAY_THU
                DayOfWeek.FRIDAY -> WEEKDAY_FRI
                DayOfWeek.SATURDAY -> WEEKDAY_SAT
                DayOfWeek.SUNDAY -> WEEKDAY_SUN
            }
    }
}
