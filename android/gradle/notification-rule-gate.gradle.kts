// SPDX-License-Identifier: Apache-2.0
// Applied by app/build.gradle.kts: the hard rule on notifications (no class of ours cancels, snoozes, acts on, replies
// to or opens a notification; no string constant names a banned class or member) as a gate of the prototype APK, the
// APK the signing helper signs. `checkPrototypeNotificationRule` runs NotificationHardRuleTest alone, over the class
// path of the debug unit tests: the classes the prototype dex is built from (the prototype build type takes debug's
// sources, its modules fall back to release, and the library modules have no debug-only sources), the vendored
// driver and `:notifications` included; the test itself fails when it did not read them. `assemblePrototype` depends
// on it, so a red rule stops the build before the APK exists, and its JUnit XML under
// build/test-results/checkPrototypeNotificationRule/ is what `run.sh precheck` reads before any signing card (a run
// without it, or with a failed or skipped test, is never signed). run.sh refuses `-x` of it (the name holds Prototype).
// A script plugin sees neither the Android Gradle plugin's classes nor the caller's functions: Gradle API only.
import java.util.concurrent.Callable

val hardRuleClass = "app.hudcompanion.sat.NotificationHardRuleTest"

// The Android plugin makes `testDebugUnitTest` only after this script ran, while `tasks.matching` (below and in
// app/build.gradle.kts) realizes this task at once: its inputs are Callables, resolved when the task graph is built
// (when that task exists), so the files and their compile tasks follow; nothing reads that task in the block itself.
val debugUnitTests = Callable { tasks.getByName<Test>("testDebugUnitTest") }

val notificationRuleGate =
    tasks.register<Test>("checkPrototypeNotificationRule") {
        description = "Runs $hardRuleClass alone: the gate of the prototype APK"
        group = "verification"
        // copy the inputs of the debug unit tests, not their dependency on running every test
        testClassesDirs = files(Callable { debugUnitTests.call().testClassesDirs })
        classpath = files(Callable { debugUnitTests.call().classpath })
        filter {
            includeTestsMatching(hardRuleClass)
            isFailOnNoMatchingTests = true
        }
    }
tasks.matching { it.name == "assemblePrototype" }.configureEach { dependsOn(notificationRuleGate) }
