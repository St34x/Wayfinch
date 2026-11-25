// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import app.hudcompanion.service.GlassesLines

/** What a tap on the Settings row "Weather location" does. */
internal enum class AskStep { REQUEST, OPEN_APP_SETTINGS }

/**
 * The platform side of a tap (the seam of [WeatherAsk.tapWith]): what the screen knows and the two things a tap can
 * do. The real one is built on an [Activity]; a test installs a fake and sees the intent as plain text, with no
 * system dialog and no settings page raised.
 */
internal interface AskPort {
    /** The id of the running build (release, debug and prototype differ): the page to open is always this app's. */
    val packageName: String

    /** The app's flag "the system dialog was shown once". */
    var asked: Boolean

    fun granted(): Boolean

    /** Android would show its dialog again. */
    fun rationale(): Boolean

    fun request(code: Int)

    /** Starts the activity of [action] with the URI text [data]. */
    fun start(
        action: String,
        data: String,
    )
}

/**
 * The in-context ask for the coarse location (WEATHER-PHONE): the Settings row "Weather location" explains in plain
 * words what is sent and to whom. A tap while the permission is missing asks Android for `ACCESS_COARSE_LOCATION`
 * (the system dialog); once Android no longer shows that dialog (refused twice or "don't ask again") it opens the
 * app's page in the system settings, where he can allow it. A tap while it is granted opens the same page, the only
 * place where Android lets him take the permission away again (WEATHER-ASK-TAP); the row follows when he comes back
 * (a revoke ends the app's process, so the page is then built anew). Refused: the weather corner shows `--`, nothing
 * else changes. Every tap writes one log line, `weather: ask step=<step>` (REQUEST or OPEN_APP_SETTINGS).
 */
internal object WeatherAsk {
    const val PERMISSION = Manifest.permission.ACCESS_COARSE_LOCATION

    /** A test replaces the answer to "is it granted"; null (always, in the app) asks Android. */
    @Volatile
    internal var test: ((Context) -> Boolean)? = null

    /** The permission now, as the row shows it and as a tap acts on it. */
    fun granted(context: Context): Boolean =
        test?.invoke(context) ?: (context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED)

    /** The step for a tap: [granted] now, [asked] before (the app's flag), [rationale]: Android shows it again. */
    fun step(
        granted: Boolean,
        asked: Boolean,
        rationale: Boolean,
    ): AskStep =
        when {
            granted || (asked && !rationale) -> AskStep.OPEN_APP_SETTINGS
            else -> AskStep.REQUEST
        }

    /** The tap on the row, from [activity]. */
    fun tap(activity: Activity) =
        tapWith(ActivityAsk(activity, PERMISSION, LOCATION_ASKED) { granted(activity) }, GlassesLines()::line)

    /** The tap on [port]: the step, one line to [log], then the dialog or the app's page in the system settings. */
    fun tapWith(
        port: AskPort,
        log: (String) -> Unit,
    ) {
        ask(port, "weather", log)
    }

    /**
     * The one in-context permission ask of the app (RU-1: the weather row and the dictation mic): the step for [port],
     * one line `<feature>: ask step=<step>` to [log], then Android's dialog or this app's page in the system settings.
     */
    fun ask(
        port: AskPort,
        feature: String,
        log: (String) -> Unit,
    ): AskStep {
        val step = step(port.granted(), port.asked, port.rationale())
        log("$feature: ask step=${step.name}")
        when (step) {
            AskStep.REQUEST -> {
                port.asked = true
                port.request(REQUEST_CODE)
            }

            AskStep.OPEN_APP_SETTINGS -> {
                port.start(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${port.packageName}")
            }
        }
        return step
    }

    private const val REQUEST_CODE = 0x3E7
    private const val LOCATION_ASKED = "location_asked"
}

/**
 * The phone microphone for the Assistant dictation (`RECORD_AUDIO`, its only user): asked through [WeatherAsk.ask]
 * on his first mic tap, never at app start. Its "asked once" flag sits beside the weather one.
 */
internal object MicAsk {
    const val PERMISSION = Manifest.permission.RECORD_AUDIO

    /** The ask port of [activity] for the microphone. */
    fun port(activity: Activity): AskPort =
        ActivityAsk(activity, PERMISSION, MIC_ASKED) {
            activity.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
        }

    private const val MIC_ASKED = "mic_asked"
}

private class ActivityAsk(
    private val activity: Activity,
    private val permission: String,
    private val askedKey: String,
    private val isGranted: () -> Boolean,
) : AskPort {
    private val prefs = activity.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override val packageName: String get() = activity.packageName

    override var asked: Boolean
        get() = prefs.getBoolean(askedKey, false)
        set(value) = prefs.edit().putBoolean(askedKey, value).apply()

    override fun granted() = isGranted()

    override fun rationale() = activity.shouldShowRequestPermissionRationale(permission)

    override fun request(code: Int) = activity.requestPermissions(arrayOf(permission), code)

    override fun start(
        action: String,
        data: String,
    ) = activity.startActivity(Intent(action, Uri.parse(data)))

    private companion object {
        const val FILE = "weather"
    }
}
