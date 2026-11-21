// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The file of the phone-state receiver of the link service (spec B-25), allowed by `LinkStartOnOpenRulesTest`. */
internal const val PHONE_STATE_RECEIVER = "PhoneStateReceiver.kt"

/**
 * Spec B-25: the phone-state receiver is registered at run time, not exported, for the screen, idle, power-save and
 * Bluetooth adapter broadcasts, unregistered by what `listen` returns, and it can start or wish nothing (it only hands
 * a line on). A source rule with planted negatives; the line itself is `PhoneLineTest`.
 */
class PhoneStateReceiverRulesTest {
    private val file = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service/$PHONE_STATE_RECEIVER")

    private fun problems(text: String): List<String> {
        val wanted =
            listOf(
                "Context.RECEIVER_NOT_EXPORTED",
                "Intent.ACTION_SCREEN_ON",
                "Intent.ACTION_SCREEN_OFF",
                "PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED",
                "PowerManager.ACTION_POWER_SAVE_MODE_CHANGED",
                "addAction(BluetoothAdapter.ACTION_STATE_CHANGED)",
                "unregisterReceiver(this)",
            )
        val banned =
            listOf(
                "LinkService",
                "LinkStartOnOpen",
                "startIfWished",
                "startForegroundService",
                "startService",
                "onVisible",
                "wanted",
                "RECEIVER_EXPORTED,",
            )
        return wanted.filterNot { it in text }.map { "missing $it" } + banned.filter { it in text }.map { "names $it" }
    }

    @Test
    fun `the phone-state receiver is runtime, not exported, the five broadcasts only, and starts nothing`() {
        assertTrue(file.isFile, "the receiver moved: vacuous rule")
        val text = file.readText()
        assertEquals(emptyList<String>(), problems(text))
        val plants =
            listOf(
                text.replace("Context.RECEIVER_NOT_EXPORTED", "Context.RECEIVER_EXPORTED"),
                text.replace("Intent.ACTION_SCREEN_OFF to", "Intent.ACTION_USER_PRESENT to"),
                text.replace("addAction(BluetoothAdapter.ACTION_STATE_CHANGED)", "Unit"),
                text.replace("app.unregisterReceiver(this)", "Unit"),
                text.replace("val bt =", "LinkService.startIfWished(context)\n        val bt ="),
            )
        plants.forEachIndexed { i, planted ->
            assertTrue(planted != text, "plant $i found no anchor")
            assertTrue(problems(planted).isNotEmpty(), "plant $i passed")
        }
    }

    private val service = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service/LinkService.kt")

    /** Spec B-22 `fgs_state` and B-25: the service writes every foreground change and owns the receiver's life. */
    private fun serviceProblems(text: String): List<String> {
        val wanted =
            listOf(
                "fgsLine(FgsState.of(done)",
                "fgsLine(FgsState.OFF",
                "receiver.listen(app)",
                "phoneWatch?.close()",
            )
        return wanted.filterNot { it in text }.map { "LinkService.kt: missing $it" }
    }

    @Test
    fun `the link service logs each foreground change and registers and unregisters the receiver`() {
        val text = service.readText()
        assertEquals(emptyList<String>(), serviceProblems(text))
        val plants =
            listOf(
                text.replace("fgsLine(FgsState.of(done), kind == Shown.WAITING)", "Unit"),
                text.replace("shown?.let { fgsLine(FgsState.OFF, it == Shown.WAITING) }", "Unit"),
                text.replace("runCatching { phoneWatch?.close() }", "Unit"),
            )
        plants.forEachIndexed { i, planted ->
            assertTrue(planted != text, "plant $i found no anchor")
            assertTrue(serviceProblems(planted).isNotEmpty(), "plant $i passed")
        }
    }
}
