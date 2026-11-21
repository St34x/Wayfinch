// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.245 QA, T1.450: the two Nearby-devices permissions live in the MAIN manifest (the release build links the
 * glasses too), scan never for location; the debug manifest adds no permission; the Prototype screen holds no
 * user-visible string literal.
 */
class PrototypePermissionRulesTest {
    private val debugRoot = File(androidRoot, "app/src/debug")
    private val debugManifest = File(debugRoot, "AndroidManifest.xml").readText()
    private val mainManifest = File(androidRoot, "app/src/main/AndroidManifest.xml").readText()

    private fun permissions(manifest: String): Map<String, String?> =
        parseXml(manifest)
            .all("uses-permission")
            .associate { it.android("name").orEmpty() to it.android("usesPermissionFlags") }

    private fun bluetoothProblems(manifest: String): List<String> {
        val declared = permissions(manifest).filterKeys { "BLUETOOTH" in it }
        val wanted = setOf("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN")
        return buildList {
            (declared.keys - wanted).forEach { add("unexpected permission $it") }
            (wanted - declared.keys).forEach { add("missing permission $it") }
            if (declared["android.permission.BLUETOOTH_SCAN"] != "neverForLocation") add("scan may derive a location")
        }
    }

    @Test
    fun `the main manifest asks for the two Nearby permissions, scan never for location`() {
        assertEquals(emptyList<String>(), bluetoothProblems(mainManifest))
        val flag = " android:usesPermissionFlags=\"neverForLocation\""
        assertTrue(bluetoothProblems(mainManifest.plant(flag, "")).isNotEmpty(), "scan without neverForLocation passed")
        val admin = "<uses-permission android:name=\"android.permission.BLUETOOTH_ADMIN\" />"
        val planted = mainManifest.plant("<application", admin + "<application")
        assertTrue(bluetoothProblems(planted).isNotEmpty(), "a planted extra Bluetooth permission passed")
    }

    @Test
    fun `the debug manifest adds no permission`() {
        assertEquals(emptyList<String>(), permissions(debugManifest).keys.toList())
        val scan = "<uses-permission android:name=\"android.permission.BLUETOOTH_SCAN\" />"
        val planted = debugManifest.plant("<application>", scan + "<application>")
        assertTrue(permissions(planted).isNotEmpty(), "the rule does not see a planted permission")
    }

    private val literal =
        Regex("""setText\(\s*"[^"]|\.text\s*=\s*"[^"]|setHint\(\s*"[^"]|\.hint\s*=\s*"[^"]|Toast\.makeText""")

    @Test
    fun `the Prototype activity holds no user-visible string literal`() {
        val activity = File(debugRoot, "kotlin/app/hudcompanion/debug/proto/PrototypeActivity.kt").readText()
        assertEquals(emptyList<String>(), literal.findAll(activity).map { it.value }.toList())
        val click = "views.send.setOnClickListener"
        val planted = activity.plant(click, "views.link.text = \"x\"\n        $click")
        assertTrue(literal.containsMatchIn(planted), "a planted literal passed")
    }
}
