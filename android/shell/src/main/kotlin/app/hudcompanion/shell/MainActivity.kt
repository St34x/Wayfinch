// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell

import android.app.Activity
import android.os.Bundle

/**
 * Launcher slot, the one exported entry. Placeholder until T1.382b: it reads nothing it was started with, opens the
 * build's start screen (the launch router of every build, [openStartScreen]) and closes before it draws, so the system
 * splash carries over to the router's window (PS-00).
 */
public class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        openStartScreen()
        finish()
    }
}
