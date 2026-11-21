// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.content.Intent
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.enroll.EnrollActivity
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * T1.371 [operator 2026-11-04]: the live way out of a revocation. When the screen it serves sees the link revoked,
 * [check] asks "enrolled or not" off the main thread (the revocation already wiped the identity before `REVOKED` was
 * shown, so the answer is no) and then opens the enrolment screen's paste input by an explicit `Intent` and closes
 * the screen: no dead end, no extra button. A phone enrolled again meanwhile stays where it is. One check at a time.
 */
internal class ReEnrolRoute(
    private val screen: Activity,
) {
    private val work: ExecutorService = Executors.newSingleThreadExecutor()
    private var checking = false

    /** Called with the screen's revoked state on the main thread; does nothing while not revoked or already asking. */
    fun check(revoked: Boolean) {
        if (!revoked || checking) return
        checking = true
        val starter = EnrolStarter.of(screen)
        work.execute {
            val enrolled = runCatching { starter.enrolled() }.getOrDefault(false)
            screen.runOnUiThread {
                checking = false
                if (!enrolled && !screen.isDestroyed && !screen.isFinishing) {
                    screen.startActivity(Intent(screen, EnrollActivity::class.java))
                    screen.finish()
                }
            }
        }
    }

    fun close() {
        work.shutdown()
    }
}
