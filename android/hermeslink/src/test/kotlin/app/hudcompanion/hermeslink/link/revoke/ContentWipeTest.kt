// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.revoke

import app.hudcompanion.core.revoke.PersistedRevokedFlag
import app.hudcompanion.core.revoke.RevocationHook
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * T1.264b (SEC S1): [registerContentWipe] only registers: nothing runs at registration, the hook runs once per
 * sequence run and in step 5, after the step-3 secret wipe and before the step-6 notice.
 */
class ContentWipeTest {
    private val order = mutableListOf<String>()
    private val sequence =
        RevocationSequence(PersistedRevokedFlag(PrefsRevokedFlagStorage(FakePrefs().prefs)), RevocationLog { })

    @Test
    fun `registering runs nothing and a revocation runs the hook once after step 3`() {
        sequence.register(RevocationStep.WIPE_SECRETS, RevocationHook { order += "secrets" })
        registerContentWipe(sequence) { order += "content" }
        assertEquals(emptyList<String>(), order)
        sequence.run()
        assertEquals(listOf("secrets", "content"), order)
        sequence.run()
        assertEquals(listOf("secrets", "content", "secrets", "content"), order)
    }

    @Test
    fun `a failing content hook is reported and the sequence still completes`() {
        registerContentWipe(sequence) { error("store locked") }
        val result = sequence.run()
        assertEquals(1, result.failures.count { it.step == RevocationStep.WIPE_CONTENT })
    }
}
