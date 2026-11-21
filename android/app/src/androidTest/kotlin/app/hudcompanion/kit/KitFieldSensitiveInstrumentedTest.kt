// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.os.Parcelable
import android.util.SparseArray
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SEC T1.382b S-6: the kit field gives its input an id, so an ordinary field puts its text into the activity's saved
 * instance state (held by the system across process death). A `sensitive` field (the enrolment paste field) does not;
 * the default stays on for normal text. Planted negative: `isSaveEnabled` left on -> the sensitive row fails.
 */
class KitFieldSensitiveInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun savedState(sensitive: Boolean): SparseArray<Parcelable> {
        val state = SparseArray<Parcelable>()
        instrumentation.runOnMainSync {
            val field = KitField(context, KitStyle(context), "Token", sensitive)
            field.value = "pairing-code-0123456789"
            field.saveHierarchyState(state)
        }
        return state
    }

    @Test
    fun anOrdinaryFieldIsSavedWithItsText() {
        assertTrue("the control saved nothing", savedState(sensitive = false).size() > 0)
    }

    @Test
    fun aSensitiveFieldLeavesNothingInTheSavedState() {
        assertEquals(0, savedState(sensitive = true).size())
    }
}
