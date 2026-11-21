// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.458, hunks H7 / H8a / H8b: the arm of an inbound `0x07` frame and of a mic packet reaches the sinks, and the
 * driver's duplicate drops are counted per arm; a one-argument sink still works (the arm is a default method).
 */
class ArmSeamTest {
    private val seen = mutableListOf<String>()

    @AfterEach
    fun reset() {
        DriverHooks.nativeAi = null
        DriverHooks.mic = null
        DriverHooks.probe = null
        Bridge.evenAiArm = DriverHooks.UNKNOWN_ARM
        DriverHooks.micArm = DriverHooks.UNKNOWN_ARM
    }

    @Test
    fun `the 0x07 sink gets the arm the driver set on this thread`() {
        DriverHooks.nativeAi =
            object : DriverHooks.NativeAiSink {
                override fun accept(payload: ByteArray) = error("the arm overload is called")

                override fun accept(
                    payload: ByteArray,
                    arm: String,
                ) {
                    seen += "$arm:${payload.size}"
                }
            }
        Bridge.sendEvenAi(byteArrayOf(8, 1))
        Bridge.evenAiArm = "L"
        Bridge.sendEvenAi(byteArrayOf(8, 1, 0x10))
        assertEquals(listOf("?:2", "L:3"), seen)
        var other = ""
        val thread = Thread { other = Bridge.evenAiArm }
        thread.start()
        thread.join()
        assertEquals(DriverHooks.UNKNOWN_ARM, other, "the arm is per thread")
    }

    @Test
    fun `a one-argument sink still gets every payload`() {
        DriverHooks.nativeAi = DriverHooks.NativeAiSink { seen += "p${it.size}" }
        Bridge.evenAiArm = "R"
        Bridge.sendEvenAi(byteArrayOf(8, 1))
        DriverHooks.mic = DriverHooks.MicSink { seen += "m${it.size}" }
        DriverHooks.micArm = "R"
        DeviceManager.getInstance().handleGlassesMicData(ByteArray(200), 40)
        DriverHooks.micDuplicate("R")
        assertEquals(listOf("p2", "m200"), seen)
    }

    @Test
    fun `the mic sink gets the arm and the duplicate count`() {
        DriverHooks.mic =
            object : DriverHooks.MicSink {
                override fun packet(data: ByteArray) = error("the arm overload is called")

                override fun packet(
                    data: ByteArray,
                    arm: String,
                ) {
                    seen += "$arm:${data.size}"
                }

                override fun duplicate(arm: String) {
                    seen += "dup:$arm"
                }
            }
        DriverHooks.micArm = "L"
        DeviceManager.getInstance().handleGlassesMicData(ByteArray(200), 40)
        DriverHooks.micDuplicate("R")
        assertEquals(listOf("L:200", "dup:R"), seen)
    }

    @Test
    fun `G2 sets the arm right before the 0x07 handler and the mic call, and counts duplicates`() {
        val text = File(G2Structure.moduleDir, "src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readText()
        assertTrue(
            "ServiceID.EVEN_AI.value -> { app.hudcompanion.g2driver.Bridge.evenAiArm = sourceKey; " +
                "handleEvenAIResponse(payload) }" in text,
        )
        assertTrue(
            "app.hudcompanion.g2driver.DriverHooks.micArm = sourceKey; " +
                "DeviceManager.getInstance().handleGlassesMicData(audioData, 40)" in text,
        )
        assertTrue("        if (!app.hudcompanion.g2driver.DriverHooks.micFresh(sourceKey, data)) {" in text)
        assertTrue("lastAudioFrame?.contentEquals" !in text, "the cross-arm content compare is gone (hunk H10)")
        val probe = "app.hudcompanion.g2driver.LinkHooks.inbound(serviceId, payload, sourceKey); when (serviceId) {"
        assertTrue("        $probe" in text)
    }

    @Test
    fun `only the probe services reach the probe sink, with the arm, and a throwing sink is survived`() {
        DriverHooks.probe = DriverHooks.ProbeSink { sid, data, arm -> seen += "${sid.toString(16)}:$arm:${data.size}" }
        for (sid in listOf(0x0D, 0x01, 0x04, 0x0E, 0x81, 0x09, 0x07, 0xE0, 0x80, 0x06)) {
            LinkHooks.inbound(sid.toByte(), byteArrayOf(8, 1), "L")
        }
        assertEquals(listOf("d:L:2", "1:L:2", "4:L:2", "e:L:2", "81:L:2", "9:L:2"), seen)
        DriverHooks.probe = DriverHooks.ProbeSink { _, _, _ -> error("sink down") }
        LinkHooks.inbound(0x0D, byteArrayOf(8, 1), "R")
        DriverHooks.probe = null
        LinkHooks.inbound(0x0D, byteArrayOf(8, 1), "R")
    }
}
