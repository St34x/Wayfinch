// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.protocol.generated.ReplyChannelSetBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Structure rules of the reply-channel lane: its source reaches no storage API (the choice is never stored on the
 * phone), the public set takes a channel id and an answer only (no free map, no extra argument), and the frame it
 * builds carries `platform` alone.
 */
class ReplyChannelSourceRulesTest {
    private val source = File("src/main/kotlin/app/hudcompanion/hermeslink/link/ReplyChannelLane.kt")

    @Test
    fun `the reply channel lane reaches no storage API`() {
        val code = source.readLines().filterNot { COMMENT.matches(it) }
        val hits = code.filter { line -> STORAGE.any { it in line } }
        assertEquals(emptyList<String>(), hits)
        val imports = code.filter { it.startsWith("import ") }.map { it.removePrefix("import ") }
        assertEquals(emptyList<String>(), imports.filterNot { name -> ALLOWED.any { name.startsWith(it) } })
    }

    @Test
    fun `the public set takes a channel id and an answer only and the set frame carries platform alone`() {
        val sets =
            ReplyChannelLane::class.java.methods
                .filter { it.name == "set" && Modifier.isPublic(it.modifiers) }
                .map { m -> m.parameterTypes.map { it.simpleName } }
        assertEquals(listOf(listOf("String", "Function1")), sets)
        val fields = ReplyChannelSetBody::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
        assertEquals(listOf("platform"), fields.map { it.name })
    }

    private companion object {
        val COMMENT = Regex("""\s*(/\*\*?|\*|//).*""")
        val STORAGE =
            listOf(
                "DataStore",
                "SharedPreferences",
                "Preferences",
                "Room",
                "File",
                "Stream",
                "WorkManager",
                "Sealed",
                "Store",
                "android.",
            )
        val ALLOWED =
            listOf(
                "app.hudcompanion.hermeslink.link.session.SessionLog",
                "app.hudcompanion.protocol.generated.",
                "kotlinx.coroutines.flow.",
            )
    }
}
