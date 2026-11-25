// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.Manifest
import android.bluetooth.BluetoothManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.debug.proto.ProtoController
import app.hudcompanion.debug.proto.ProtoDispatchers
import app.hudcompanion.debug.proto.ProtoGlasses
import app.hudcompanion.debug.proto.ProtoLink
import app.hudcompanion.debug.proto.ProtoProcess
import app.hudcompanion.glasses.port.FakeGlasses
import app.hudcompanion.glasses.port.GlassesSettings
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.GlassesWish
import app.hudcompanion.service.LinkWish
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesControls
import app.hudcompanion.state.GlassesMirrorInput
import app.hudcompanion.state.GlassesMirrorInput.Battery
import app.hudcompanion.state.GlassesMirrorInput.DisplayOn
import app.hudcompanion.state.GlassesMirrorInput.Forgot
import app.hudcompanion.state.GlassesMirrorInput.Link
import app.hudcompanion.state.GlassesMirrorInput.WidgetsSent
import app.hudcompanion.state.GlassesMirrorProcess
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.state.QuickRowInputs
import app.hudcompanion.ui.home.GlassesPictureView
import app.hudcompanion.ui.home.PreviewColours
import app.hudcompanion.ui.home.PreviewInk
import app.hudcompanion.ui.home.WeatherCell
import app.hudcompanion.ui.home.WeatherGlyphs
import app.hudcompanion.ui.pages.HomeFacts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

/**
 * GS-4 on the emulator, through the debug build's real `HomeFeed` over a controller whose glasses are a fake, with
 * the process's glasses mirror (`GlassesMirrorProcess`) fed by the test as GS-3 will feed it: the Home mirror draws
 * the phone's own copy of the glasses screen (the dashboard copy: date, battery, two-row clock, the widget text),
 * green while the mirror proves the display on, grey while it is off or UNKNOWN, also in the case and after a forget;
 * a battery change alone redraws Home (the found bug). The ink is counted on the preview's own drawing: green = green
 * clearly above red and blue; grey = the off ink of [PreviewInk] on the picture view. T1.263b r2 (darker zone): the
 * window shows the full-width zone round the mirror, no frame at its bounds (the rim is the zone) and an ink of 3:1 or
 * more on the zone, dark and light ([assertInZone]).
 * Screenshots (412 x 915): `T1380SHOT gs4-home-{on,off}-{dark,light}`, `notif-count-home-{before,after}` (NOTIF-COUNT).
 */
class HomePictureInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val glasses = FakeGlassesText()
    private val settings = FakeGlasses() // T1.462: the Silent tile writes the glasses' silent frame through this port
    private val pinned = ProtoGlasses({ glasses }, scope, pinKept = { true })
    private val extra = mutableListOf<ShellActivity>()
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    private class QuietLink : ProtoLink {
        override val state: StateFlow<LinkStatus> = MutableStateFlow(LinkStatus())
        override val messages: Flow<MsgOutBody> = emptyFlow()
        override val refusals: Flow<LaneRefusal> = emptyFlow()

        override fun start() = Unit

        override fun stop() = Unit

        override fun send(text: String): String? = null
    }

    /** The counted ink of the preview: [green] pixels and pixels of the exact [grey] page ink. */
    private data class Ink(
        val green: Int,
        val grey: Int,
    )

    @After
    fun tearDown() {
        extra.forEach { instrumentation.runOnMainSync { it.finish() } }
        ProtoProcess.install(null)
        GlassesMirrorProcess.holder.apply(Forgot(0))
        LinkWish(rig.target).wanted = false
        GlassesWish(rig.target).wanted = false
        QuickRowInputs(SettingsStore(PrefsSettingsStorage(rig.target), SettingsLog {})).use { it.setPaused(false) }
        GlassesControls.port = null
        GlassesControls.publish(GlassesSettings.UNKNOWN)
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
        scope.cancel()
    }

    /** [night] theme, Nearby granted, adapter on, wishes set, a pinned controller over [glasses], connected; Home. */
    private fun connectedHome(night: Boolean = true): ShellActivity {
        display.shell(if (night) "cmd uimode night yes" else "cmd uimode night no")
        Thread.sleep(NIGHT_MS)
        GlassesMirrorProcess.holder.apply(Forgot(0))
        listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN).forEach {
            instrumentation.uiAutomation.grantRuntimePermission(rig.target.packageName, it)
        }
        display.shell("svc bluetooth enable")
        waitFor("the Bluetooth adapter", BLUETOOTH_WAIT_MS) { adapterOn() }
        assumeTrue("the emulator's Bluetooth adapter cannot be turned on: the live feed reads G3", adapterOn())
        LinkWish(rig.target).wanted = true
        GlassesWish(rig.target).wanted = true
        settings.linkUp()
        GlassesControls.port = settings
        val controller = ProtoController(QuietLink(), pinned, ProtoDispatchers(Dispatchers.Main, Dispatchers.Default))
        ProtoProcess.install(controller)
        rig.onMain {
            controller.open { }
            controller.connectGlasses()
        }
        val activity = rig.show().also { extra += it }
        rig.onMain { glasses.setState(GlassesTextState.CONNECTED) }
        waitForWord(activity, R.string.app_home_glasses_connected)
        return activity
    }

    private fun adapterOn(): Boolean {
        val manager = rig.target.getSystemService(BluetoothManager::class.java)
        return runCatching { manager?.adapter?.isEnabled == true }.getOrDefault(false)
    }

    private fun waitFor(
        what: String,
        ms: Long = WAIT_MS,
        done: () -> Boolean,
    ): Boolean {
        val end = System.currentTimeMillis() + ms
        while (!done() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        return done().also { if (!it) println("T1263 waited in vain for $what") }
    }

    private fun waitForWord(
        activity: ShellActivity,
        word: Int,
    ) {
        val want = rig.target.getString(word)
        val read = { tileWord(activity) }
        waitFor("the tile word $want") { read() == want }
        assertEquals("the tile did not follow the glasses", want, read())
    }

    /** The pixels of [view] as it draws itself now (main thread). */
    private fun drawn(view: View): IntArray {
        val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(shot))
        val pixels = IntArray(shot.width * shot.height)
        shot.getPixels(pixels, 0, shot.width, 0, 0, shot.width, shot.height)
        return pixels
    }

    private fun pictureView(activity: ShellActivity): View {
        val card = checkNotNull(activity.home).preview
        return (0 until card.childCount).map(card::getChildAt).single { it is GlassesPictureView }
    }

    /** Counts the green of the whole preview card and the grey-page ink of its picture view (none while hidden). */
    private fun ink(activity: ShellActivity): Ink =
        rig.onMain {
            val grey = PreviewInk.of(PreviewColours.of(KitStyle(activity).night), 1f, false).lit
            val picture = pictureView(activity)
            val greys = if (picture.visibility == View.VISIBLE) drawn(picture).count { near(it, grey) } else 0
            Ink(drawn(checkNotNull(activity.home).preview).count(::isGreen), greys)
        }

    /** The whole window as the screen shows it, drawn in software. */
    private class Shot(
        val width: Int,
        val pixels: IntArray,
    ) {
        fun at(
            x: Int,
            y: Int,
        ): Int = pixels[y * width + x]
    }

    private fun window(activity: ShellActivity): Shot =
        rig.onMain {
            val root = activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            val pixels = IntArray(root.width * root.height)
            bitmap.getPixels(pixels, 0, root.width, 0, 0, root.width, root.height)
            Shot(root.width, pixels)
        }

    private fun bounds(view: View): Rect =
        rig.onMain {
            val at = IntArray(2).also { view.getLocationInWindow(it) }
            Rect(at[0], at[1], at[0] + view.width, at[1] + view.height)
        }

    private fun hex(colour: Int) = "#%06X".format(colour and 0xFFFFFF)

    /**
     * T1.263b r2, the mirror zone as drawn: a full-width band in the step-darker tone (dark `surface_well`, light
     * `surface_variant`: written out here) round the mirror that ends above the quick row (the page `background`
     * between them); the mirror has no frame (operator 2026-11-15): the zone is the colour right outside it and
     * every pixel of its rim; inside, the zone is the commonest colour and the commonest ink reads [MIN_CONTRAST].
     */
    private fun assertInZone(
        activity: ShellActivity,
        what: String,
    ) {
        val style = rig.onMain { KitStyle(activity) }
        val zone = (if (style.night) style.surfaceWell else style.surfaceVariant) or OPAQUE
        val page = style.background or OPAQUE
        assertTrue("$what: the zone tone is not darker than the page", contrast(zone, BLACK) < contrast(page, BLACK))
        val home = rig.onMain { checkNotNull(activity.home) }
        val shot = window(activity)
        val (band, mirror, row) = listOf(home.zone, home.preview, home.quickRow).map(::bounds)
        val (cx, cy) = mirror.centerX() to mirror.centerY()
        val sides = (band.top until band.bottom).flatMap { listOf(shot.at(0, it), shot.at(shot.width - 1, it)) }
        val around = listOf(shot.at(mirror.left - 1, cy), shot.at(mirror.right, cy), shot.at(cx, mirror.top - 1))
        val offZone = (sides + around + shot.at(cx, mirror.bottom) + shot.at(cx, band.top)).filter { it != zone }
        assertEquals("$what: band not ${hex(zone)} edge to edge", emptyList<String>(), offZone.distinct().map(::hex))
        val gap = shot.at(cx, (band.bottom + row.top) / 2)
        assertTrue("$what: the zone runs into the quick row (${hex(gap)})", band.bottom < row.top && gap == page)
        val xs = mirror.left until mirror.right
        val ys = mirror.top until mirror.bottom
        val rim =
            xs.flatMap { listOf(shot.at(it, ys.first), shot.at(it, ys.last)) } +
                ys.flatMap { listOf(shot.at(xs.first, it), shot.at(xs.last, it)) }
        val offRim = rim.filter { it != zone }.distinct().map(::hex)
        assertEquals("$what: the rim is not ${hex(zone)} all round (a frame)", emptyList<String>(), offRim)
        val counts = xs.flatMap { x -> ys.map { y -> shot.at(x, y) } }.groupingBy { it }.eachCount()
        assertEquals("$what: the glasses' black is not the zone", hex(zone), hex(counts.maxBy { it.value }.key))
        val ink = counts.filterKeys { it != zone }.maxBy { it.value }.key
        val inkRatio = contrast(ink, zone)
        println("T1263B2 $what: ink ${hex(ink)} %.2f:1 on ${hex(zone)}".format(inkRatio))
        assertTrue("$what: the ink ${hex(ink)} is $inkRatio:1 on the zone", inkRatio >= MIN_CONTRAST)
    }

    private fun contrast(
        a: Int,
        b: Int,
    ): Double {
        fun linear(c: Int) = (c / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }

        fun luminance(c: Int) = 0.2126 * linear(ch(c, 16)) + 0.7152 * linear(ch(c, 8)) + 0.0722 * linear(ch(c, 0))
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun ch(
        colour: Int,
        shift: Int,
    ) = (colour ushr shift) and 0xFF

    private fun isGreen(colour: Int) = ch(colour, 8) - max(ch(colour, 16), ch(colour, 0)) > GREEN_MARGIN

    private fun near(
        colour: Int,
        want: Int,
    ) = listOf(16, 8, 0).all { abs(ch(colour, it) - ch(want, it)) <= GREY_SLACK }

    private fun waitForInk(
        activity: ShellActivity,
        what: String,
        wanted: (Ink) -> Boolean,
    ) {
        waitFor(what) { wanted(ink(activity)) }
        val now = ink(activity)
        assertTrue("$what: $now", wanted(now))
    }

    private fun shoot(name: String) {
        rig.settle()
        ScreenConformance().shoot(name, logcat = true)
    }

    @Test
    fun theCopyIsGreenWhileTheDisplayIsActiveAndGreyWhenOff() = copy(night = true)

    @Test
    fun theCopyReadsInTheLightThemeToo() = copy(night = false)

    /** GS-4: the phone's own copy of the glasses screen, green while the mirror proves the display on, else grey. */
    private fun copy(night: Boolean) {
        val theme = if (night) "dark" else "light"
        val activity = connectedHome(night)
        rig.onMain { checkNotNull(activity.home).weather = { FAKE_WEATHER } } // WEATHER-PHONE: no server here
        // 55 %: three of five bars lit and two unlit, the state R45 shows (the screenshot compares it side by side)
        feed(Link(GlassesState.G5_CONNECTED, null, 1), Battery(55, false, 1), WidgetsSent(listOf(WIDGET), 1))
        waitForInk(activity, "display UNKNOWN: the copy in grey") { greyCopy(it) }
        assertFalse("display UNKNOWN: the copy reads on", on(activity))
        feed(DisplayOn(true, 2))
        waitForInk(activity, "display on: the copy in green") { it.green >= MIN_INK }
        assertTrue("display on: the copy does not read on", on(activity))
        shoot("gs4-home-on-$theme")
        feed(DisplayOn(false, 3))
        waitForInk(activity, "display off: the copy in grey") { greyCopy(it) }
        assertFalse("display off: the copy reads on", on(activity))
        assertInZone(activity, "display off, $theme")
        shoot("gs4-home-off-$theme")
        rig.settle()
        rig.onMain { checkNotNull(activity.home).render(IN_CASE) }
        waitForInk(activity, "in the case: the copy in grey") { greyCopy(it) }
        assertEquals(rig.target.getString(R.string.app_home_glasses_in_case), tileWord(activity))
        assertEquals(View.VISIBLE, rig.onMain { checkNotNull(activity.home).preview.visibility })
        assertInZone(activity, "in the case, $theme")
    }

    private fun tileWord(activity: ShellActivity): String =
        rig.onMain {
            checkNotNull(activity.home)
                .tile.stateView.text
                .toString()
        }

    private fun lineTexts(activity: ShellActivity): List<String> =
        rig.onMain { checkNotNull(activity.home).tile.lineViews.map { it.text.toString() } }

    @Test
    fun aBatteryChangeAloneRedrawsHome() {
        val activity = connectedHome()
        feed(Link(GlassesState.G5_CONNECTED, null, 1), Battery(85, false, 1))
        val first = listOf(rig.target.getString(R.string.app_home_battery_g2, 85))
        waitFor("the tile line of 85") { lineTexts(activity) == first }
        assertEquals("the mirror battery did not reach Home", first, lineTexts(activity))
        feed(Battery(42, false, 2)) // nothing else changes: before GS-4 Home did not redraw here
        val second = listOf(rig.target.getString(R.string.app_home_battery_g2, 42))
        waitFor("the tile line of 42") { lineTexts(activity) == second }
        assertEquals("a battery change alone did not redraw Home", second, lineTexts(activity))
    }

    @Test
    fun forgetLeavesTheCopyGrey() {
        val activity = connectedHome()
        feed(Link(GlassesState.G5_CONNECTED, null, 1), DisplayOn(true, 1))
        waitForInk(activity, "display on: green") { it.green >= MIN_INK }
        feed(Forgot(2))
        waitForInk(activity, "forgot: the copy in grey") { greyCopy(it) }
    }

    /**
     * NOTIF-COUNT: the count of the glasses' settings report reaches the bell of the copy (bottom right of the left
     * part, R45), and the link drop's UNKNOWN report brings `--` back (the read when Home opens: `HomeJoinTest`).
     */
    @Test
    fun theBellShowsTheGlassesCountAndDashesAfterTheLinkDrop() {
        val activity = connectedHome()
        rig.onMain { checkNotNull(activity.home).weather = { FAKE_WEATHER } }
        feed(Link(GlassesState.G5_CONNECTED, null, 1), Battery(55, false, 1))
        rig.settle()
        val dashes = bellCorner(activity)
        shoot("notif-count-home-before")
        GlassesControls.publish(GlassesSettings(unread = 4)) // what the port publishes for a reply with tag 19 = 4
        waitFor("the bell redrawn with the count") { !bellCorner(activity).contentEquals(dashes) }
        assertEquals(4, GlassesMirrorProcess.holder.mirror.value.unread)
        assertFalse("the count did not reach the bell", bellCorner(activity).contentEquals(dashes))
        shoot("notif-count-home-after")
        GlassesControls.publish(GlassesSettings.UNKNOWN) // the port's report after a link drop
        waitFor("the bell back to dashes") { bellCorner(activity).contentEquals(dashes) }
        assertTrue("a link drop did not bring back --", bellCorner(activity).contentEquals(dashes))
    }

    /** The pixels of the bell corner of the copy: the bottom of the left part's right half (R45), no clock digit. */
    private fun bellCorner(activity: ShellActivity): IntArray =
        rig.onMain {
            val view = pictureView(activity)
            val all = drawn(view)
            val (w, h) = view.width to view.height
            val xs = w * 3 / 16 until w * 3 / 8
            (h * 17 / 20 until h).flatMap { y -> xs.map { x -> all[y * w + x] } }.toIntArray()
        }

    private fun feed(vararg inputs: GlassesMirrorInput) = inputs.forEach(GlassesMirrorProcess.holder::apply)

    private fun on(activity: ShellActivity): Boolean = rig.onMain { checkNotNull(activity.home).preview.on }

    /** The copy in grey: no green at all and the off ink of a drawn copy (the clock alone leaves far more). */
    private fun greyCopy(ink: Ink): Boolean = ink.green == 0 && ink.grey >= MIN_INK

    private companion object {
        const val WAIT_MS = 10_000L
        const val BLUETOOTH_WAIT_MS = 15_000L
        const val POLL_MS = 100L
        const val NIGHT_MS = 2_000L
        const val GREEN_MARGIN = 60
        const val OPAQUE = -0x1000000
        const val BLACK = -0x1000000
        const val GREY_SLACK = 3
        const val MIN_INK = 200

        /** Every ink of the mirror against the zone: 3:1 (WCAG 1.4.11) or more. */
        const val MIN_CONTRAST = 3.0

        /** The widget text row Q24 sends (spec section 4, `widgets`). */
        const val WIDGET = "Wayfinch widget OK"

        /** WEATHER-PHONE: a fixed answer for the weather cell (the emulator has no server): partly cloudy, 21c. */
        val FAKE_WEATHER = WeatherCell(WeatherGlyphs.PARTLY_DAY, "21c")
        val FULL = BatteryPill.Level(100, low = false, charging = false)
        val IN_CASE = HomeFacts(LinkRowState.UP, null, GlassesState.G5C_IN_CASE, FULL, caseLevel = 64)
    }
}
