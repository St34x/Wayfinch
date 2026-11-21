// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import app.hudcompanion.R
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.enroll.EnrollActivity
import app.hudcompanion.shell.ScreenCapture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The launch router of every build (PS-00, T1.382a, CODE-DIFF 1-3): the launcher slot (`shell/MainActivity`) opens it
 * by the class name `shell_start_screen`. It reads the enrolled and revoked state off the main thread ([Router]), holds
 * the system splash until the answer is there (at most [Router.HOLD_MS]), opens exactly one screen by an explicit
 * `Intent` and closes. Not exported, no intent filter; it reads nothing it was started with.
 */
class RouterActivity : Activity() {
    private val work: ExecutorService = Executors.newSingleThreadExecutor()
    private var holding = true

    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        holdSplash()
        val starter = EnrolStarter.of(this)
        val home = RouterTestHome.name ?: getString(R.string.router_home_screen)
        work.execute {
            val route = Router.route(starter)
            runOnUiThread {
                if (!isDestroyed) {
                    startActivity(Intent().setClassName(this, target(route, home)))
                    finish()
                }
            }
        }
    }

    override fun onDestroy() {
        work.shutdown()
        super.onDestroy()
    }

    /** PS-00 Hold: no frame is drawn (the splash stays) until the route is open or [Router.HOLD_MS] passed. */
    private fun holdSplash() {
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (holding) return false
                    content.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            },
        )
        content.postDelayed({
            holding = false
            content.invalidate()
        }, Router.HOLD_MS)
    }

    private fun target(
        route: Route,
        home: String,
    ): String =
        when (route) {
            Route.ENROL_FIRST_RUN, Route.ENROL_REVOKED -> EnrollActivity::class.java.name
            Route.HOME -> home
            Route.STORAGE_ERROR -> StorageErrorActivity::class.java.name
        }
}
