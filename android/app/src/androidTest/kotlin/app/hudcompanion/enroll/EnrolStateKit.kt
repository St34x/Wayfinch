// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import app.hudcompanion.enroll.ScreenKit.WAIT_S
import app.hudcompanion.enroll.ScreenKit.eventually
import app.hudcompanion.enroll.ScreenKit.onScreen
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.enroll.ScreenKit.target
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** QA T1.23l: what the rows of [EnrolStateEdgesInstrumentedTest] share. */
internal const val QA_FINGERPRINT = "5CD2 52FB 0CE8 9324"
internal const val QA_DEVICE_ID = "dev-t123l-qa"
internal const val QA_PLANTED = "plantedQaMessageT123l"

internal fun openScreen(link: String) = ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link))

internal fun str(
    id: Int,
    vararg args: Any,
): String = target.getString(id, *args)

internal fun see(
    screen: ActivityScenario<EnrollActivity>,
    text: String,
) = eventually("shows: $text") { shown(screen).any { text in it } }

internal fun isSecure(screen: ActivityScenario<EnrollActivity>): Boolean =
    onScreen(screen) { it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }

/** Waits until the process-wide attempt ended, then empties the holder as a leaving screen would. */
internal fun settleHolder() {
    eventually("no attempt still waiting") { EnrolHolder.current()?.state !is EnrolScreenState.Waiting }
    EnrolHolder.current()?.let { EnrolHolder.release(it) }
}

internal fun holds(
    bytes: ByteArray,
    secret: String,
): Boolean {
    val haystack = String(bytes, Charsets.ISO_8859_1)
    return listOf(Charsets.UTF_8, Charsets.UTF_16LE).any {
        haystack.contains(String(secret.toByteArray(it), Charsets.ISO_8859_1))
    }
}

internal fun logcat(): String {
    val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "raw"))
    return process.inputStream.bufferedReader().use { it.readText() }
}

/** Reports [QA_FINGERPRINT] as the key's, then waits for [gate] and returns [result]; every throw point is scripted. */
internal class PhasedStarter : EnrolStarter {
    @Volatile var gate = CountDownLatch(0)

    @Volatile var checkGate = CountDownLatch(0)

    @Volatile var result: EnrolResult = EnrolResult.Failed

    @Volatile var throwsAfterTap: Throwable? = null

    @Volatile var checkThrows: RuntimeException? = null

    @Volatile var busy = false

    /** T1.23m: what "enrolled or not" answers (the re-enrol confirm rows). */
    @Volatile var enrolledPhone = false

    /** B3 (SEC-SPEC-06): what "another server" answers for every payload. */
    @Volatile var otherServerLink = false
    val started = AtomicInteger()

    override fun startupCheck(): EnrolResult? {
        checkThrows?.let { throw it }
        check(checkGate.await(WAIT_S, TimeUnit.SECONDS)) { "the check was never released" }
        return null
    }

    override fun inProgress(): Boolean = busy

    override fun enrolled(): Boolean = enrolledPhone

    override fun otherServer(parsed: EnrolmentPayload.Parsed): Boolean = otherServerLink

    override fun start(
        parsed: EnrolmentPayload.Parsed,
        keyShown: (String) -> Unit,
    ): EnrolResult {
        started.incrementAndGet()
        keyShown(QA_FINGERPRINT)
        throwsAfterTap?.let { throw it }
        check(gate.await(WAIT_S, TimeUnit.SECONDS)) { "the attempt was never released" }
        return result
    }
}
