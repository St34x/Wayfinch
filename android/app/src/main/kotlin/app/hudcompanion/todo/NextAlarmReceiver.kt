// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import app.hudcompanion.modules.todo.NextAlarm
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The phone's next alarm from the system (`AlarmManager.getNextAlarmClock()`, no permission, SAT-DT-264-04) as a local
 * time in the phone's zone; null when none is set. The change broadcast is [ALARM_CHANGED].
 */
internal class SystemNextAlarm(
    private val alarms: AlarmManager,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : NextAlarm {
    override fun next(): LocalDateTime? =
        alarms.nextAlarmClock?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it.triggerTime), zone()) }
}

/** The system broadcast sent when the next alarm clock changes. */
internal const val ALARM_CHANGED: String = AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED

/**
 * The app's second receiver (beside the boot receiver; its source rule is in the app's SAT tests): registered at
 * run time, not exported, for [ALARM_CHANGED] only, and it calls [onChanged] (the module's glance refresh) and
 * nothing else; it never starts the link.
 */
internal class NextAlarmReceiver(
    private val onChanged: () -> Unit,
) : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action == ALARM_CHANGED) onChanged()
    }

    fun listen(app: Context) {
        app.registerReceiver(this, IntentFilter(ALARM_CHANGED), Context.RECEIVER_NOT_EXPORTED)
    }
}
