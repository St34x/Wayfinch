// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud

import app.hudcompanion.moduleapi.docs.installedManifests
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * T1.427: the modules join the `:module-api` test runtime only. A consumer of `testFixtures(project(":module-api"))`,
 * like this module, must not get a `:modules:*` project (and its manifest) through the fixtures.
 */
class ModuleFixturesExportNoModuleTest {
    @Test
    fun `a consumer of the module-api test fixtures sees no module on its classpath`() {
        assertEquals(emptyList<String>(), installedManifests().map { it.id })
    }
}
