// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/** T1.22a: proves the managed-device path runs an instrumented test of this module on the emulator. */
class SmokeTest {
    @Test
    fun instrumentationContextHasTheModulePackage() {
        val context = InstrumentationRegistry.getInstrumentation().context
        assertEquals("app.hudcompanion.hermeslink.test", context.packageName)
    }
}
