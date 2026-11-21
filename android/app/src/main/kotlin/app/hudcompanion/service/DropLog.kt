// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import app.hudcompanion.BuildConfig
import app.hudcompanion.glasses.text.link.ArmFacts
import app.hudcompanion.glasses.text.link.LinkDrop
import app.hudcompanion.glasses.text.link.LinkDropSink
import java.io.File
import java.util.concurrent.Executors

/** The phone side of one drop record (spec B-74 `phone`, `bt`): what the phone was doing when the link ended. */
internal data class PhoneState(
    val screenOn: Boolean?,
    val idle: Boolean?,
    val powerSave: Boolean?,
    val serviceRunning: Boolean,
    val battery: Int?,
    val standbyBucket: Int? = null,
    val importance: Int? = null,
    val batteryExempt: Boolean? = null,
    val bluetooth: String? = null,
)

/** The app side of one drop record: the ladder (attempt number, the wait before it) and the app version. */
internal data class DropContext(
    val attempt: Int,
    val delayMs: Long?,
    val phone: PhoneState,
    val app: String?,
)

/**
 * T1.450 drop log, in release builds too: one line per glasses link end with the full field list of spec B-74, wall
 * time in ms, the glasses side ([LinkDrop]), the ladder, the phone state and the app version. `last_tx`/`last_rx` per
 * arm are `<wall ms>/<uptime ms>` (B-18), `rssi` per arm the last read with a keep-alive (B-15), `fw` the versions
 * `L<left>,R<right>` (B-11). A field with no value yet is written as `-` (absent). No address, name, serial or text.
 * [format] is pure.
 */
internal object DropLine {
    private const val ABSENT = "-"

    fun format(
        nowMs: Long,
        drop: LinkDrop,
        ctx: DropContext,
    ): String = (glassesSide(nowMs, drop) + phoneSide(ctx) + extras(drop, ctx)).joinToString(" ")

    private fun glassesSide(
        nowMs: Long,
        drop: LinkDrop,
    ): List<String> {
        val arms = drop.arms
        return listOf(
            "t=$nowMs",
            "arm=${drop.arm}",
            "gatt_status=${drop.gattStatus ?: ABSENT}",
            "state_before=${drop.stateBefore ?: ABSENT}",
            "uptime_ms=${drop.livedMs ?: ABSENT}",
            "ended_by=${drop.endedBy ?: ABSENT}",
            "last_tx_l=${arms?.lastTxLeft ?: ABSENT}",
            "last_rx_l=${arms?.lastRxLeft ?: ABSENT}",
            "last_tx_r=${arms?.lastTxRight ?: ABSENT}",
            "last_rx_r=${arms?.lastRxRight ?: ABSENT}",
            "write_fail=${arms?.writeFail ?: ABSENT}",
        )
    }

    private fun phoneSide(ctx: DropContext): List<String> {
        val phone = ctx.phone
        return listOf(
            "screen=${yesNo(phone.screenOn)}",
            "idle=${yesNo(phone.idle)}",
            "power_save=${yesNo(phone.powerSave)}",
            "standby_bucket=${phone.standbyBucket ?: ABSENT}",
            "importance=${phone.importance ?: ABSENT}",
            "fgs=${yesNo(phone.serviceRunning)}",
            "battery_exempt=${yesNo(phone.batteryExempt)}",
            "bt=${phone.bluetooth ?: ABSENT}",
            "attempt=${ctx.attempt}",
            "delay_ms=${ctx.delayMs ?: ABSENT}",
        )
    }

    private fun extras(
        drop: LinkDrop,
        ctx: DropContext,
    ): List<String> =
        listOf(
            "battery_glasses=${drop.glassesBattery ?: ABSENT}",
            "battery_phone=${ctx.phone.battery ?: ABSENT}",
            "mtu_l=${drop.mtuLeft ?: ABSENT}",
            "mtu_r=${drop.mtuRight ?: ABSENT}",
            "priority_l=${drop.priority ?: ABSENT}",
            "priority_r=${drop.priority ?: ABSENT}",
        ) + armFacts(drop.arms) + tail(drop, ctx)

    /** Spec B-15 `rssi` per arm, B-11 `fw`. */
    private fun armFacts(arms: ArmFacts?): List<String> =
        listOf(
            "rssi_l=${arms?.rssiLeft ?: ABSENT}",
            "rssi_r=${arms?.rssiRight ?: ABSENT}",
            "fw=${arms?.firmware ?: ABSENT}",
        )

    private fun tail(
        drop: LinkDrop,
        ctx: DropContext,
    ): List<String> =
        listOf(
            "app=${ctx.app ?: ABSENT}",
            "by=${drop.closedBy}",
            "reason=${drop.reason}",
            "keepalive_sent_ago_ms=${drop.lastSentAgoMs ?: ABSENT}",
            "reply_ago_ms=${drop.lastEchoAgoMs ?: ABSENT}",
        )
}

/** A yes / no fact of a log line; `-` when not known. */
internal fun yesNo(value: Boolean?): String =
    when (value) {
        true -> "yes"
        false -> "no"
        null -> "-"
    }

/** A Bluetooth adapter state as a word (spec B-25 `bt`); null for any other value (none, an unknown one). */
internal fun btWord(state: Int?): String? =
    when (state) {
        BluetoothAdapter.STATE_ON -> "on"
        BluetoothAdapter.STATE_OFF -> "off"
        BluetoothAdapter.STATE_TURNING_ON -> "turning_on"
        BluetoothAdapter.STATE_TURNING_OFF -> "turning_off"
        else -> null
    }

/**
 * The drop log file. Spec B-77 / rule R10: no size limit by default; [max] (a setting, off = null) keeps only the
 * newest lines when set. Not thread-safe: one writer thread.
 */
internal class DropRing(
    private val file: File,
    private val max: Int? = null,
) {
    private var count = -1

    fun append(line: String) {
        val bound = max ?: return file.appendText(line + "\n")
        if (count < 0) count = if (file.exists()) file.readLines().size else 0
        file.appendText(line + "\n")
        count++
        if (count > bound + SLACK) {
            val kept = file.readLines().takeLast(bound)
            file.writeText(kept.joinToString("\n", postfix = "\n"))
            count = kept.size
        }
    }

    fun lines(): List<String> = if (file.exists()) file.readLines().takeLast(max ?: Int.MAX_VALUE) else emptyList()

    companion object {
        /** Only for a user-set bound (spec B-77: off by default). */
        const val MAX_LINES = 2_000
        const val SLACK = 100
        const val FILE_NAME = "glasses-drops.txt"

        fun of(context: Context): DropRing = DropRing(File(context.applicationContext.filesDir, FILE_NAME))
    }
}

/** The ladder as the drop log reads it: the attempt number and the wait before it (null = none yet). */
internal data class LadderNow(
    val attempt: Int,
    val delayMs: Long?,
)

/** The app's [LinkDropSink]: adds the phone state, the ladder and the app version, writes on its own thread. */
internal class DropLog(
    private val app: Context,
    private val ladder: () -> LadderNow,
) : LinkDropSink {
    init {
        known = app.applicationContext
    }

    override fun drop(record: LinkDrop) {
        val now = System.currentTimeMillis()
        val up = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
        val rung = runCatching { ladder() }.getOrDefault(LadderNow(-1, null))
        writer.execute {
            val ctx = DropContext(rung.attempt, rung.delayMs, PhoneFacts.now(app), BuildConfig.VERSION_NAME)
            val line = DropLine.format(now, record, ctx)
            runCatching { DropRing.of(app).append(line) }
            runCatching { JsonLogFile.of(app).append(JsonLine.of(line, up, DROP_EVENT)) }
        }
    }

    internal companion object {
        /** Spec B-73: the `ev` of a drop record (its line has no `ev=` of its own). */
        const val DROP_EVENT = "drop"
        private val writer =
            Executors.newSingleThreadExecutor { Thread(it, "glasses-drop-log").apply { isDaemon = true } }

        /** The app context for [glassesText] (set by the first [DropLog] or [appendLine]); null in a JVM test. */
        @Volatile private var known: Context? = null

        /** Spec B-25: one more line of the file (a `phone_state` / `bt_state` line), on the same one writer. */
        fun appendLine(
            app: Context,
            line: String,
        ) {
            known = app.applicationContext
            writer.execute {
                runCatching { DropRing.of(app).append(line) }
                runCatching { JsonLogFile.of(app).append(JsonLine.of(line, 0L, LINE_EVENT)) }
            }
        }

        /** Spec B-73: one masked glasses-layer text line ([GlassesLines]) as a JSON line, once a context is set. */
        fun glassesText(line: String) {
            val app = known ?: return
            runCatching {
                val clock = PhoneClock.now()
                val json = JsonLine.text(clock.wallMs, clock.upMs, line)
                writer.execute { runCatching { JsonLogFile.of(app).append(json) } }
            }
        }

        private const val LINE_EVENT = "line"
    }
}

/**
 * T1.450: the phone facts the link layer reports (spec B-74 `phone`, `bt`; B-23 the missing battery exemption). Read
 * only: the link service asks nothing of the user and starts no screen; the Glasses page owns the one-time ask.
 */
internal object PhoneFacts {
    fun now(app: Context): PhoneState {
        val power = app.getSystemService(PowerManager::class.java)
        val battery = app.getSystemService(BatteryManager::class.java)
        return PhoneState(
            screenOn = power?.isInteractive,
            idle = power?.isDeviceIdleMode,
            powerSave = power?.isPowerSaveMode,
            serviceRunning = LinkService.glassesHeld || LinkService.linkRunning,
            battery = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            standbyBucket = runCatching { bucket(app) }.getOrNull(),
            importance = runCatching { importance() }.getOrNull(),
            batteryExempt = BatteryExemption.granted(app),
            bluetooth = bluetooth(app),
        )
    }

    /** The app standby bucket (10 = active ... 45 = restricted). */
    private fun bucket(app: Context): Int? = app.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket

    /** This process's importance (100 = foreground, 125 = foreground service, ...). */
    private fun importance(): Int =
        ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance

    /** The adapter state as a word; null when it cannot be read (no adapter, a refused read). */
    private fun bluetooth(app: Context): String? =
        runCatching { btWord(app.getSystemService(BluetoothManager::class.java)?.adapter?.state) }.getOrNull()
}

/** Spec B-23: whether the app is exempt from battery optimisation now; null = not known. Read only. */
internal object BatteryExemption {
    fun granted(app: Context): Boolean? =
        app.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(app.packageName)
}
