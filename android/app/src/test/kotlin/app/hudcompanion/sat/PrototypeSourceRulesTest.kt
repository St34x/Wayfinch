// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.245 PROTO-A source rules: SAT-PL-A2 (manifest), A3 (no BLE or driver API in the screen, S01 amendment), A9 (the
 * release build holds none of it; the prototype source set compiles `src/debug`), the single collector of `messages`
 * and `refusals`, and the plain-text rule of SAT-PL-A6. Each rule runs on a planted negative.
 */
class PrototypeSourceRulesTest {
    private val debugRoot = File(androidRoot, "app/src/debug")
    private val manifest = File(debugRoot, "AndroidManifest.xml").readText()
    private val create = "super.onCreate(savedInstanceState)"

    /** The production sources of the debug set (not its tests under `test/`), by path relative to `src/debug`. */
    private fun protoSources(): Map<String, String> =
        File(debugRoot, "kotlin")
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(debugRoot).invariantSeparatorsPath to it.readText() }

    private fun activity(): Pair<String, String> =
        protoSources().entries.single { it.key.endsWith("proto/PrototypeActivity.kt") }.toPair()

    /** T1.384a: the conversation moved to the main source set; its sources, by path under `conversation/`. */
    private fun conversationSources(): Map<String, String> {
        val base = File(androidRoot, "app/src/main/kotlin/app/hudcompanion")
        return File(base, "conversation")
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(base).invariantSeparatorsPath to it.readText() }
    }

    private val bleNames = Regex("""android\.bluetooth|app\.hudcompanion\.g2driver|BluetoothAdapter|BluetoothGatt""")

    /** T1.386a: the glasses controller moved to the main source set; the rule follows it (path under `src/main`). */
    private val controllerKey = "main/service/GlassesController.kt"

    private fun controller(): Pair<String, String> {
        val file = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service/GlassesController.kt")
        return controllerKey to file.readText()
    }

    private fun bleUses(files: Map<String, String>) =
        files
            .filterKeys { "/proto/" in it || it == controllerKey }
            .flatMap { (path, text) -> bleNames.findAll(text).map { "$path: ${it.value}" }.toList() }

    @Test
    fun `A3 the screen holds no bluetooth or driver reference`() {
        assertTrue(protoSources().keys.any { it.endsWith("proto/ProtoGlasses.kt") }, "the walk reached the screen")
        assertEquals(emptyList<String>(), bleUses(protoSources() + controller()))
        val key = protoSources().keys.single { it.endsWith("proto/ProtoGlasses.kt") }
        val alias = "internal typealias ProtoGlasses ="
        val planted = protoSources().getValue(key).plant(alias, "import android.bluetooth.BluetoothAdapter\n\n$alias")
        assertTrue(bleUses(mapOf(key to planted)).isNotEmpty(), "a planted BluetoothAdapter import passed")
        val (path, text) = controller()
        val head = "internal class GlassesController("
        val moved = text.plant(head, "import android.bluetooth.BluetoothAdapter\n\n$head")
        assertTrue(bleUses(mapOf(path to moved)).isNotEmpty(), "a planted import in the moved controller passed")
    }

    private val collects = Regex("""\b(messages|refusals|replies)\b\s*\.\s*(collect\w*|launchIn|onEach|first)""")
    private val lifecycle = Regex("""repeatOnLifecycle|lifecycleScope""")

    private fun collectors(files: Map<String, String>) = files.filterValues { collects.containsMatchIn(it) }.keys

    @Test
    fun `messages and refusals are collected in exactly one file and never in a lifecycle scope`() {
        val files = protoSources() + conversationSources()
        assertEquals(
            setOf("conversation/ConversationController.kt"),
            collectors(files),
            "collectors: ${collectors(files)}",
        )
        assertEquals(emptySet<String>(), files.filterValues { lifecycle.containsMatchIn(it) }.keys)
        val (key, text) = activity()
        val planted = text.plant(create, "$create\n link.messages.collect { }")
        assertEquals(2, collectors(files + (key to planted)).size, "a second collector in the activity passed")
    }

    private fun manifestProblems(text: String): List<String> {
        val doc = parseXml(text)
        val screen = doc.all("activity").filter { it.android("name")?.endsWith("PrototypeActivity") == true }
        return buildList {
            if (screen.size != 1) add("expected one PrototypeActivity, found ${screen.size}")
            screen.forEach {
                if (it.android("exported") != "false") add("exported")
                if (it.children("intent-filter").isNotEmpty()) add("intent filter")
            }
        }
    }

    @Test
    fun `A2 the debug manifest declares the screen unexported without an intent filter`() {
        assertEquals(emptyList<String>(), manifestProblems(manifest))
        val name = "android:name=\".debug.proto.PrototypeActivity\"\n            android:exported="
        val exported = manifest.plant("${name}\"false\"", "${name}\"true\"")
        assertTrue(manifestProblems(exported).isNotEmpty(), "an exported screen passed")
        val end = "android:screenOrientation=\"portrait\" />\n\n        <provider"
        val filter = manifest.plant(end, "android:screenOrientation=\"portrait\"><intent-filter/></activity><provider")
        assertTrue(manifestProblems(filter).isNotEmpty(), "an intent filter passed")
    }

    @Test
    fun `A9 the release manifest has no Prototype screen and the prototype source set compiles src debug`() {
        assertTrue("PrototypeActivity" !in mergedManifest(), "release manifest names the screen")
        val build = File(androidRoot, "app/build.gradle.kts").readText()
        listOf("manifest.srcFile(\"src/debug/AndroidManifest.xml\")", "kotlin.directories.add(\"src/debug/kotlin\")")
            .forEach { assertTrue(it in build, "the prototype source set lacks $it") }
        val main = File(androidRoot, "app/src/main").walkTopDown().filter { it.isFile }
        assertTrue(main.none { "PrototypeActivity" in it.readText() || ".debug.proto" in it.readText() })
    }

    @Test
    fun `A7 T1_339 ProtoProcess has no settable link source and the screen's only link comes from LinkEntry`() {
        val files = protoSources()
        assertEquals(emptyList<String>(), foreignLinks(files))
        val key = files.keys.single { it.endsWith("proto/ProtoProcess.kt") }
        val obj = "internal object ProtoProcess {"
        val restored = "$obj\n    @Volatile\n    var linkSource: () -> ProtoLink = { HermesProtoLink(HermesLink(p)) }"
        assertTrue(foreignLinks(files + (key to files.getValue(key).plant(obj, restored))).size >= 2)
    }

    private fun foreignLinks(files: Map<String, String>): List<String> {
        val process = files.entries.single { it.key.endsWith("proto/ProtoProcess.kt") }.value
        val wraps = files.flatMap { (path, text) -> wrap.findAll(text).map { path to it.value }.toList() }
        val owned = fromOwner.all { it.containsMatchIn(process) }
        return buildList {
            if (settable.containsMatchIn(process)) add("ProtoProcess holds a settable link source")
            if (wraps.size != 1) add("HermesProtoLink( called ${wraps.size} times: $wraps")
            if (!owned) add("ProtoProcess does not wrap LinkEntry.get(app).link()")
            files.forEach { (path, text) -> if (builds.containsMatchIn(text)) add("$path builds a HermesLink") }
        }
    }

    private val settable = Regex("""linkSource|\bvar\b[^\n]*(ProtoLink|->)""")
    private val wrap = Regex("""(?<!class )\bHermesProtoLink\(""")

    /** The screen's link: the owner's `link()`, asked only after the chat entry (AC-3: its wipe hook comes first). */
    private val fromOwner =
        listOf(
            Regex("""ProtoController\(\{ chatLink\(app(, wait)?\) \}"""),
            // ATT-5: the wrap may take the `/files/` uploader of the same owner, asked per send (LinkEntry.uploader)
            Regex(
                """ChatEntry\.first\(app\) \{ LinkEntry\.get\(app\)\.link\(\) \}\?\.let \{\s*""" +
                    """HermesProtoLink\(it(, wait)?, ChatEntry\.get\(app\)\.log\)""" +
                    """( \{ LinkEntry\.get\(app\)\.uploader\(\) \})?\s*\}""",
            ),
        )
    private val builds = Regex("""(?<!class )\bHermesLink\(""")

    @Test
    fun `A8 T1_339 no app main source names LinkEntry or the debug wiring`() {
        val main = File(androidRoot, "app/src/main").walkTopDown().filter { it.isFile }.toList()
        assertTrue(main.any { it.extension == "kt" }, "app/src/main not scanned")
        val named = Regex("""LinkEntry|ProtoProcess|HermesProtoLink|app\.hudcompanion\.debug""")
        assertEquals(emptyList<String>(), main.filter { named.containsMatchIn(it.readText()) }.map { it.path })
        assertTrue(named.containsMatchIn("val owner = LinkEntry.get(this)"), "a planted LinkEntry passed")
    }

    @Test
    fun `A8 the voice chain's chat lookup peeks and never takes the entry with get on the main thread`() {
        val files = protoSources()
        val key = files.keys.single { it.endsWith("proto/ProtoProcess.kt") }
        val text = files.getValue(key)
        assertEquals(emptyList<String>(), voiceChatProblems(text))
        assertTrue("c.voice.chat = voiceChat()" in text, "the controller's voice chain is not wired to voiceChat()")
        val planted = text.plant("{ ChatEntry.peek()?.log }", "{ ChatEntry.get(app).log }")
        assertTrue(voiceChatProblems(planted).isNotEmpty(), "a planted ChatEntry.get on the voice turn passed")
    }

    private fun voiceChatProblems(text: String): List<String> {
        val line = Regex("""fun voiceChat\(\)[^\n]*""").find(text)?.value ?: return listOf("no voiceChat()")
        return buildList {
            if ("ChatEntry.peek()" !in line) add("voiceChat() does not peek")
            if ("ChatEntry.get" in line) add("voiceChat() takes the entry with get (refuses the main thread)")
        }
    }

    // Rule A6 covers the debug prototype screen only, which shows no chat Markdown. The Assistant tab (Markwon core,
    // https links on a tap, no image, no raw HTML) is covered by its own source rules in ui/pages.
    private val rich =
        Regex("""Html\.|Linkify|autoLink|LinkMovementMethod|Markwon|Color\.parseColor|0x[Ff]{2}[0-9A-Fa-f]{6}""")

    @Test
    fun `A6 the screen shows answers as plain text with no link detection and no hard-coded colour`() {
        val (_, text) = activity()
        assertEquals(emptyList<String>(), rich.findAll(text).map { it.value }.toList())
        val planted = text.plant(create, "$create\n Linkify.addLinks(x, 1)")
        assertTrue(rich.containsMatchIn(planted), "a planted Linkify call passed")
    }

    @Test
    fun `A7 the screen window is FLAG_SECURE and no code of the screen writes a log line`() {
        val (_, text) = activity()
        assertTrue("ScreenCapture.apply(this)" in text, "FLAG_SECURE is not decided by the helper (T1.371)")
        val logging = Regex("""\bLog\.|println\(|Timber""")
        val all = (protoSources().filterKeys { "/proto/" in it } + conversationSources()).values.joinToString("\n")
        assertTrue(conversationSources().isNotEmpty(), "the walk reached the conversation")
        assertTrue(logging.findAll(all).none(), "a logging call in the screen")
    }
}
