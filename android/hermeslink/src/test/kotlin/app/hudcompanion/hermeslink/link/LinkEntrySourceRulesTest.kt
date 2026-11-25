// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.enroll.EnrolEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * T1.339 source and surface rules of the link owner: A1 (where it lives), A2 (nothing compiled in), A5 (no second
 * revoke wiring or identity store, debug sources included), A6 (the public surface takes no key, alias, URL or link),
 * SEC R1 (only the active alias), R2 (the owner collects nothing) and R6 (fixed log lines). Each rule also runs on an
 * in-test planted negative.
 */
class LinkEntrySourceRulesTest {
    private val main = File("src/main/kotlin/app/hudcompanion/hermeslink")
    private val ownerFiles =
        listOf("link/LinkEntry.kt", "link/LinkOwner.kt", "link/tls/KeystoreIdentity.kt").map { File(main, it) }
    private val protoProcess = File("../app/src/debug/kotlin/app/hudcompanion/debug/proto/ProtoProcess.kt")

    private fun texts(files: List<File>): Map<String, String> = files.associate { it.path to it.readText() }

    @Test
    fun `A1 the owner lives in link and no enrolment file names HermesLink`() {
        ownerFiles.forEach { assertTrue(it.isFile, "missing $it") }
        val enroll = File(main, "enroll").walk().filter { it.extension == "kt" }.toList()
        assertTrue(enroll.size > 1, "enroll not scanned")
        assertEquals(emptyList<String>(), enroll.filter { it.name == "LinkEntry.kt" }.map { it.path })
        assertEquals(emptyList<String>(), hermesLinkNames(texts(enroll)))
        val planted = mapOf("enroll/LinkEntry.kt" to "public class LinkEntry { fun link(): HermesLink? = null }")
        assertEquals(1, hermesLinkNames(planted).size)
    }

    private fun hermesLinkNames(files: Map<String, String>) =
        files.filterValues { text -> text.lines().any { !COMMENT.matches(it) && "HermesLink" in it } }.keys.toList()

    @Test
    fun `A2 the owner files and ProtoProcess hold no server, pin or certificate literal`() {
        val files = texts(ownerFiles + protoProcess)
        assertEquals(emptyList<String>(), compiledIn(files))
        val key = ownerFiles.first().path
        val fallback = "\nprivate const val FALLBACK = \"wss://hermes.invalid\""
        val planted = files + (key to files.getValue(key) + fallback)
        assertEquals(1, compiledIn(planted).size)
    }

    private fun compiledIn(files: Map<String, String>) =
        files.flatMap { (path, text) -> LITERALS.findAll(text).map { "$path: ${it.value}" }.toList() }

    @Test
    fun `A2 no build script defines a server, origin, host, url or link field`() {
        val scripts = listOf(File("build.gradle.kts"), File("../app/build.gradle.kts"))
        scripts.forEach { assertTrue(it.isFile, "missing $it") }
        assertEquals(emptyList<String>(), scripts.flatMap { serverFields(it.readText()) })
        assertEquals(1, serverFields("buildConfigField(\"String\", \"SERVER_ORIGIN\", \"x\")").size)
    }

    private fun serverFields(text: String) = SERVER_FIELD.findAll(text).map { it.value }.toList()

    @Test
    fun `A5 R2 the debug sources build no revoke wiring or identity store and the owner collects nothing`() {
        val debug = File("../app/src/debug/kotlin").walk().filter { it.extension == "kt" }.toList()
        assertTrue(debug.any { it.name == "ProtoProcess.kt" }, "debug sources not scanned")
        assertEquals(emptyList<String>(), builds(texts(debug + ownerFiles)))
        val second = "    private val revoke = RevokeWiring(prefs, tokens, log)"
        assertEquals(1, builds(mapOf("LinkEntry.kt" to second)).size)
        assertEquals(emptyList<String>(), collects(texts(ownerFiles)))
        assertEquals(1, collects(mapOf("LinkEntry.kt" to "scope.launch { link.messages.collect { } }")).size)
    }

    private fun builds(files: Map<String, String>) =
        files.flatMap { (path, text) -> GRAPH.findAll(text).map { "$path: ${it.value}" }.toList() }

    private fun collects(files: Map<String, String>) = files.filterValues { COLLECTS.containsMatchIn(it) }.keys.toList()

    @Test
    fun `R1 the Keystore identity reads only the alias it is given`() {
        val text = File(main, "link/tls/KeystoreIdentity.kt").readText()
        assertEquals(emptyList<String>(), otherAliases(text))
        val anyAlias = text.replace("val name = alias()", "val name = store.aliases().toList().first()")
        assertEquals(1, otherAliases(anyAlias).size)
    }

    private fun otherAliases(text: String) = OTHER_ALIAS.findAll(text).map { it.value }.toList()

    @Test
    fun `R6 every owner log line is a fixed token`() {
        val text = texts(ownerFiles).values.joinToString("\n")
        assertTrue("ports.log(" in text, "no log call found")
        assertEquals(emptyList<String>(), loose(text))
        assertEquals(1, loose("ports.log(\"link owner: built origin=\$origin\")").size)
    }

    private fun loose(text: String) =
        LOG_CALL
            .findAll(text)
            .map { it.groupValues[1] }
            .filterNot { FIXED.matches(it) }
            .toList()

    @Test
    fun `A6 the public surface is link and get, and takes no key, identity, alias, url or link`() {
        val methods =
            LinkEntry::class.java.declaredMethods
                .filter { isOpen(it.modifiers, it.name) }
        // ATT-5: `uploader` (the `/files/` uploader over the owner's own link source, null while link() gives none);
        // FILES-FROM-AGENT-2: `downloader` takes only ReceivedFiles, none of the parameters A6 forbids
        assertEquals(setOf("link", "onSwapped", "uploader", "downloader"), methods.map { it.name }.toSet())
        assertEquals(
            setOf("get"),
            LinkEntry.Companion::class.java.declaredMethods
                .filter { isOpen(it.modifiers, it.name) }
                .map { it.name }
                .toSet(),
        )
        val params = methods.flatMap { it.parameterTypes.toList() }.map { it.simpleName }
        assertEquals(emptyList<String>(), params.filter { it in FORBIDDEN })
        assertTrue(EnrolEntry::class.java.declaredMethods.none { it.name == "getKeys" }, "keys is public")
    }

    private fun isOpen(
        modifiers: Int,
        name: String,
    ) = Modifier.isPublic(modifiers) && '$' !in name

    private companion object {
        val COMMENT = Regex("""\s*(/\*\*?|\*|//).*""")
        val LITERALS =
            Regex("""wss://|https?://|\b\d{1,3}(\.\d{1,3}){3}\b|sha256/|BEGIN [A-Z ]*(CERTIFICATE|KEY)|\.example\.""")
        val SERVER_FIELD = Regex("""buildConfigField\([^)]*"[A-Z_]*(SERVER|ORIGIN|HOST|URL|LINK)[A-Z_]*"""")
        val GRAPH = Regex("""(?<!class )\b(RevokeWiring|IdentityStores|DeviceKeys)\(""")
        val COLLECTS = Regex("""\b(messages|refusals)\b""")
        val OTHER_ALIAS = Regex("""\.aliases\(|ALIAS_PREFIX|activeAlias|hermeslink-""")
        val LOG_CALL = Regex("""ports\.log\(([^)]*)\)""")
        val FIXED = Regex(""""link owner: [a-z =_]+"|"link owner: none reason=\${'$'}reason"""")
        val FORBIDDEN =
            setOf(
                "DeviceKeyManager",
                "LinkIdentity",
                "LinkInputs",
                "LinkSource",
                "HermesLink",
                "String",
                "URL",
                "URI",
                "KeyStore",
                "DeviceKeys",
                "X509KeyManager",
            )
    }
}
