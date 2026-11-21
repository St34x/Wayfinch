// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Every driver message builder behind a row of [FrameGuard.ALLOWED] builds a payload the guard allows: the strict walk
 * of the field-1 reader must not refuse what the hardware-proven builders write. The builders are private objects of
 * the vendored `G2.kt` (reached by reflection); the covered rows must be exactly the allowed rows, so a row without a
 * builder here, or a builder that stops matching its row, fails.
 */
class DriverBuilderFramesTest {
    private val guard = FrameGuard()
    private val covered = mutableSetOf<Pair<Int, Int>>()
    private val magics = listOf(0, 1, 77, 0x7FFFFFFF, -1)
    private val texts = listOf("", "Hello glasses", "x".repeat(300), "caf\u00e9 \u4e2d\u6587")

    private fun builder(
        owner: String,
        method: String,
        vararg args: Any?,
    ): ByteArray {
        val cls = Class.forName("app.hudcompanion.g2driver.sgcs.$owner")
        val instance = cls.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        val target = cls.declaredMethods.single { it.name == method }.apply { isAccessible = true }
        return target.invoke(instance, *args) as ByteArray
    }

    private fun check(
        service: Int,
        command: Int,
        payload: ByteArray,
    ) {
        val decision = guard.decide(service, payload)
        assertTrue(decision.allowed, "${decision.line} expected cmd=$command")
        assertTrue(decision.line.startsWith("ALLOW svc=0x%02X cmd=%d ".format(service, command)), decision.line)
        covered += service to command
    }

    private fun hubText(
        id: Int,
        content: String,
    ): ByteArray = builder(HUB, "textContainerProperty", 0, 0, 576, 288, 0, 0, 0, 0, id, "text", true, content)

    private fun settingsFrames() {
        for (magic in magics) {
            check(0x80, 4, builder(SETTINGS, "authCmd", magic))
            check(0x80, 5, builder(SETTINGS, "pipeRoleChange", magic))
            check(0x80, 128, builder(SETTINGS, "timeSync", magic, 1_790_000_000_000L))
            check(0x80, 128, builder(SETTINGS, "timeSync", magic, 0L))
            check(0x80, 14, builder(SETTINGS, "baseHeartbeat", magic))
            check(0x09, 2, builder(G2_SETTING, "requestInfo", magic))
            // T1.462: the display-settings builders, one setting per frame (SettingsRow)
            check(0x09, 1, builder(G2_SETTING, "setBrightness", magic, -1, true))
            check(0x09, 1, builder(G2_SETTING, "setBrightness", magic, -1, false))
            check(0x09, 1, builder(G2_SETTING, "setBrightness", magic, 100, false))
            check(0x09, 1, builder(G2_SETTING, "setScreenHeight", magic, 12))
            check(0x09, 1, builder(G2_SETTING, "setScreenDepth", magic, 2))
            check(0x09, 1, builder(G2_SETTING, "setHeadUpSwitch", magic, true))
            check(0x09, 1, builder(G2_SETTING, "setHeadUpSwitch", magic, false))
            check(0x09, 1, builder(G2_SETTING, "setHeadUpAngle", magic, 0))
            check(0x09, 1, builder(G2_SETTING, "setHeadUpAngle", magic, 60))
        }
    }

    @Test
    fun `the driver's head-up builders give the reference bytes and pass, the reference's two-value frame does not`() {
        // even-g2-protocol tests/test_g2_device_settings.py:220-221 (magic 1): one value per frame passes the guard
        val hex = { bytes: ByteArray -> bytes.joinToString("") { "%02x".format(it) } }
        assertEquals("080110011a0422020800", hex(builder(G2_SETTING, "setHeadUpSwitch", 1, false)))
        assertEquals("080110011a0422020801", hex(builder(G2_SETTING, "setHeadUpSwitch", 1, true)))
        assertEquals("080110011a042202101e", hex(builder(G2_SETTING, "setHeadUpAngle", 1, 30)))
        for (angle in listOf(0, 20, 40, 60)) check(0x09, 1, builder(G2_SETTING, "setHeadUpAngle", 1, angle))
        val both = byteArrayOf(0x08, 0x01, 0x10, 0x01, 0x1A, 0x06, 0x22, 0x04, 0x08, 0x01, 0x10, 0x1E)
        assertTrue(guard.decide(0x09, both).line.startsWith("DENY svc=0x09 cmd=1 "), "switch and angle in one frame")
    }

    private fun hubFrames() {
        val none = emptyList<ByteArray>()
        for (magic in magics) {
            for (text in texts.filter { it.isNotEmpty() }) {
                val containers = listOf(hubText(1, text), hubText(2, text))
                check(0xE0, 0, builder(HUB, "createPageMessage", containers, none, magic, null))
                check(0xE0, 7, builder(HUB, "rebuildPageMessage", containers, none, magic, null))
                check(0xE0, 7, builder(HUB, "rebuildPageMessage", containers, none, magic, 3))
                check(0xE0, 5, builder(HUB, "updateTextMessage", 1, 0, text.length, text))
            }
            check(0xE0, 0, builder(HUB, "createPageMessage", none, none, magic, null))
            check(0xE0, 9, builder(HUB, "shutdownMessage", 0))
            check(0xE0, 9, builder(HUB, "shutdownMessage", 1))
            check(0xE0, 12, builder(HUB, "heartbeatMessage", magic))
        }
    }

    /** A page with image boxes, and image uploads over the fragment sizes the driver sends (up to 4096 bytes). */
    private fun imageFrames() {
        val tiles = (0 until 4).map { builder(HUB, "imageContainerProperty", it * 144, 0, 144, 96, 20 + it, "tile$it") }
        for (magic in magics) {
            check(0xE0, 0, builder(HUB, "createPageMessage", listOf(hubText(1, "")), tiles, magic, null))
            check(0xE0, 7, builder(HUB, "rebuildPageMessage", listOf(hubText(1, "")), tiles, magic, null))
        }
        for (size in listOf(1, 127, 128, 2000, 4096)) {
            val data = ByteArray(size) { (it xor 0x55).toByte() }
            for (index in listOf(0, 1, 2)) {
                val name = "tile$index"
                check(0xE0, 3, builder(HUB, "updateImageRawDataMessage", 20, name, 255, 10_000, 0, index, size, data))
                check(0xE0, 3, builder(HUB, "updateImageRawDataMessage", 21, null, 0, size, 0, index, size, data))
            }
        }
    }

    /** The driver's own mic on / mic off messages (`audioControlMessage`) with every magic random of the list. */
    private fun micFrames() {
        for (magic in magics) {
            check(0xE0, 15, builder(HUB, "audioControlMessage", true, magic))
            check(0xE0, 15, builder(HUB, "audioControlMessage", false, magic))
        }
    }

    /** The Even AI rows: the driver's CTRL ENTER / EXIT (`aiCtrl`) and our codec (`NativeAiFrames`) for the rest. */
    private fun nativeAiFrames() {
        for (magic in magics) {
            check(0x07, 1, builder(NATIVE_AI, "aiCtrl", magic, 2))
            check(0x07, 1, builder(NATIVE_AI, "aiCtrl", magic, 3))
            for (text in texts.filter { it.isNotEmpty() }) {
                check(0x07, 3, NativeAiFrames.ask(magic, text))
                NativeAiFrames.replyChunks(text).forEach { check(0x07, 5, NativeAiFrames.replyChunk(magic, it)) }
                check(0x07, 5, NativeAiFrames.replyEnd(magic))
            }
            check(0x07, 2, NativeAiFrames.vadEnd(magic))
            check(0x07, 4, NativeAiFrames.analyse(magic))
            NativeAiPrompt.entries.forEach { check(0x07, 7, NativeAiFrames.prompt(magic, it)) }
            check(0x07, 9, NativeAiFrames.heartbeat(magic, 2))
        }
    }

    @Test
    fun `the driver CTRL builder and the Even AI codec build allowed frames`() = nativeAiFrames()

    @Test
    fun `the driver Hey Even on and off and its SKILL builder are denied, cmd 10 and 6 stay shut`() {
        for (magic in magics) {
            for (on in listOf(true, false)) {
                val config = builder(NATIVE_AI, "setHeyEven", magic, on)
                assertTrue(guard.decide(0x07, config).line.startsWith("DENY svc=0x07 cmd=10 "), "on=$on")
            }
            val skill = builder(NATIVE_AI, "triggerSkill", magic, 3, 0, "x", 1, 1)
            assertTrue(guard.decide(0x07, skill).line.startsWith("DENY svc=0x07 cmd=6 "))
        }
    }

    @Test
    fun `the device settings builders of the allowed rows build allowed frames`() = settingsFrames()

    @Test
    fun `the hub builders of the allowed rows build allowed frames`() = hubFrames()

    @Test
    fun `the image builders build allowed frames, page create and rebuild with image boxes included`() = imageFrames()

    @Test
    fun `the driver mic on and mic off builders build allowed frames`() = micFrames()

    /**
     * T1.457: the widget rows have no driver builder; our own builders cover them (any magic 0..255, both clocks and
     * units), and the driver's own dashboard builder stays denied on the same row.
     */
    private fun widgetFrames() {
        check(0x01, 2, WidgetFrames.prelude())
        for (magic in listOf(0L, 0x2AL, 0x9DL, 255L)) {
            for (twelve in listOf(true, false)) {
                check(0x01, 2, WidgetFrames.settings(magic, twelve, !twelve))
            }
            check(0x0C, 2, WidgetFrames.list(magic))
            check(0x01, 4, WidgetFrames.ack4(magic, 1))
        }
        for (magic in magics) {
            val clear = builder("CalendarProto", "calendarClear", magic, 1, 1)
            assertTrue(guard.decide(0x01, clear).line.startsWith("DENY svc=0x01 cmd=2 "), "calendarClear magic=$magic")
        }
    }

    @Test
    fun `our widget builders build allowed frames, the driver's dashboard builder does not`() = widgetFrames()

    /** The driver has no `0x1F` builder (Mentra `G2.kt`: no 0x1F); our read-only info request is the row's builder. */
    private fun layoutFrames() {
        for (magic in listOf(0L, 0x2AL, 0x9DL, 255L)) check(0x1F, 0, LayoutFrames.info(magic))
    }

    /**
     * The driver's notification control builders (`NotificationProto`, the vendored `G2.kt`): CTRL with the values the
     * settings can give passes, the whitelist off passes, the whitelist on and a display time of 4 are denied. The
     * file frames have no driver builder yet (host shims); `NotifyRowTest` and `NotifyFileTest` cover them by bytes.
     */
    @Test
    fun `the driver's notification CTRL and whitelist-off builders build allowed frames, whitelist on does not`() {
        val owner = "NotificationProto"
        for (magic in listOf(0, 1, 77, 255)) {
            for (enable in 0..1) {
                for (time in listOf(3, 5, 10)) {
                    val frame = builder(owner, "notificationCtrl", magic, enable, 1 - enable, time, enable)
                    assertTrue(guard.decide(0x04, frame).line.startsWith("ALLOW svc=0x04 cmd=1 "), "t=$time e=$enable")
                }
            }
            val off = builder(owner, "whitelistCtrl", magic, 1)
            assertTrue(guard.decide(0x04, off).line.startsWith("ALLOW svc=0x04 cmd=3 "), "magic=$magic")
            val on = builder(owner, "whitelistCtrl", magic, 0)
            assertTrue(guard.decide(0x04, on).line.startsWith("DENY svc=0x04 cmd=3 "), "whitelist disable 0")
            val four = builder(owner, "notificationCtrl", magic, 1, 0, 4, 1)
            assertTrue(guard.decide(0x04, four).line.startsWith("DENY svc=0x04 cmd=1 "), "display time 4")
        }
    }

    @Test
    fun `the builders cover exactly the allowed rows`() {
        settingsFrames()
        hubFrames()
        imageFrames()
        micFrames()
        nativeAiFrames()
        widgetFrames()
        layoutFrames()
        val rows = FrameGuard.ALLOWED.flatMap { (service, commands) -> commands.map { service to it } }.toSet()
        assertEquals(rows, covered)
    }

    private companion object {
        const val SETTINGS = "DevSettingsProto"
        const val G2_SETTING = "G2SettingProto"
        const val HUB = "EvenHubProto"
        const val NATIVE_AI = "EvenAIProto"
    }
}
