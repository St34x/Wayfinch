// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * T1.371 (SEC I5): the per-activity callback [ScreenCapture.apply] registers, so each screen re-reads the screenshot
 * setting when it resumes ([ScreenCapture.refresh]); every other moment of the lifecycle is ignored. The decision
 * itself stays in [ScreenCapture].
 */
internal object ResumeRefresh : Application.ActivityLifecycleCallbacks {
    override fun onActivityResumed(activity: Activity): Unit = ScreenCapture.refresh(activity)

    override fun onActivityCreated(
        activity: Activity,
        savedInstanceState: Bundle?,
    ): Unit = Unit

    override fun onActivityStarted(activity: Activity): Unit = Unit

    override fun onActivityPaused(activity: Activity): Unit = Unit

    override fun onActivityStopped(activity: Activity): Unit = Unit

    override fun onActivitySaveInstanceState(
        activity: Activity,
        outState: Bundle,
    ): Unit = Unit

    override fun onActivityDestroyed(activity: Activity): Unit = Unit
}
