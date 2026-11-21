// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.383b r10 (REV-383b R4): a device test that shows Home on a live `ShellActivity` must not depend on what an earlier
 * class left in the device's notification setting. Home's real hooks read `areNotificationsEnabled()`; with it off,
 * banner 8 fills the slot above the preview and moves every box down 100 dp. The cure is in the shared rig: `ShellRig`
 * builds its `KitRig` with `NotificationsOn()`, and `KitRig.before` calls `enable()`. (Run b66b's red
 * `HomeLiveFeedInstrumentedTest` was another banner, the STOPPED one, and is fixed in that class.) So the rule holds
 * when (1) both lines are there, and (2) every androidTest source that names
 * `ShellActivity` either goes through `ShellRig` or is one of the reviewed route / launch classes below (they only wait
 * for the activity and read no geometry of Home). A new class that opens the shell on its own fails here until it uses
 * `ShellRig` or is reviewed and listed. Planted negatives: either line removed, a new unrigged class.
 */
class HomeDeviceIsolationRulesTest {
    private val base = "app/src/androidTest/kotlin/app/hudcompanion"
    private val shellRig = Regex("""\bShellRig\b""")
    private val shellActivity = Regex("""\bShellActivity\b""")

    /** Launch / route classes that name the shell only to wait for it (reviewed, no Home geometry read). */
    private val reviewed =
        setOf(
            "EnrolContinueOpensHomeInstrumentedTest.kt",
            "RevokeReenrolEndToEndInstrumentedTest.kt",
            "RouterLaunchEdgesInstrumentedTest.kt",
            "RouterLaunchInstrumentedTest.kt",
            "ScreenshotSettingAllActivitiesInstrumentedTest.kt",
            "ShellForeignTaskInstrumentedTest.kt",
            "ShellTaskInstrumentedTest.kt",
            "StartScreenEdgesInstrumentedTest.kt",
            "StartScreenInstrumentedTest.kt",
            "StartScreenRealDamagedStoresInstrumentedTest.kt",
            "LinkStartOnOpenInstrumentedTest.kt",
        )

    private fun read(path: String) = File(androidRoot, "$base/$path").readText()

    private fun sources(): Map<String, String> =
        File(androidRoot, base)
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associate { it.name to it.readText() }

    /** What is wrong with the rig [shell] / [kit] and the sources [files] (name to text). */
    private fun problems(
        shell: String,
        kit: String,
        files: Map<String, String>,
    ): List<String> =
        buildList {
            if ("NotificationsOn()" !in shell) add("ShellRig does not build its KitRig with NotificationsOn()")
            if ("notifications?.enable()" !in kit) add("KitRig.before does not enable the notifications")
            files
                .filter { (name, text) -> name != "ShellRig.kt" && shellActivity.containsMatchIn(text) }
                .filter { (name, text) -> !shellRig.containsMatchIn(text) && name !in reviewed }
                .keys
                .forEach { add("$it names ShellActivity without ShellRig and is not reviewed") }
        }

    @Test
    fun `every device test that opens the shell gets the notifications on from the rig`() {
        val files = sources()
        assertEquals(emptyList<String>(), problems(read("ui/ShellRig.kt"), read("kit/KitRig.kt"), files))
        val unrigged = files.filter { (n, t) -> shellActivity.containsMatchIn(t) && !shellRig.containsMatchIn(t) }
        assertEquals(reviewed, unrigged.keys, "the reviewed list is stale")
    }

    @Test
    fun `the rig really switches the app notifications on`() {
        val rule = read("kit/NotificationsOn.kt")
        assertTrue("POST_NOTIFICATION allow" in rule, "the appop is not set to allow")
        assertTrue("POST_NOTIFICATIONS" in rule, "the runtime permission is not granted")
        assertTrue("check(enabled())" in rule, "the rule does not fail when the notifications stay off")
    }

    @Test
    fun `planted negatives are caught`() {
        val files = sources()
        val shell = read("ui/ShellRig.kt")
        val kit = read("kit/KitRig.kt")
        assertTrue(problems(shell.plant("NotificationsOn()", "null"), kit, files).isNotEmpty(), "ShellRig plant passed")
        assertTrue(problems(shell, kit.plant("notifications?.enable()", "Unit"), files).isNotEmpty(), "KitRig plant")
        val open = "class NewHomeInstrumentedTest { val a = ShellActivity::class.java }"
        assertTrue(problems(shell, kit, files + ("NewHomeInstrumentedTest.kt" to open)).isNotEmpty(), "new class")
    }
}
