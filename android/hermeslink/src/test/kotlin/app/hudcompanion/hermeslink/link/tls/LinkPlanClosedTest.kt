// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier

/**
 * Security G1: `:app` can neither build a [LinkPlan.Connect] nor read the client or the token-bearing request, also
 * from Java (SEC N-1): the internal members are `@JvmSynthetic`, so a mangled `$` name is no way in either.
 */
class LinkPlanClosedTest {
    private val type = LinkPlan.Connect::class.java
    private val companion = Class.forName("${type.name}\$Companion")

    @Test
    fun `no public constructor of Connect`() {
        assertEquals(
            emptyList<String>(),
            type.declaredConstructors
                .filter {
                    Modifier.isPublic(it.modifiers) &&
                        !it.isSynthetic
                }.map { it.toString() },
        )
    }

    @Test
    fun `no public getter of Connect returns a Request or an OkHttpClient, mangled names included`() {
        val open =
            type.methods.filter {
                it.returnType == Request::class.java ||
                    it.returnType == OkHttpClient::class.java
            }
        assertTrue(type.declaredMethods.any { it.returnType == Request::class.java }, "positive control: the getter")
        assertEquals(emptyList<String>(), open.filter { !it.isSynthetic }.map { it.toString() })
    }

    @Test
    fun `the companion builds no Connect for Java callers`() {
        val builders = companion.declaredMethods.filter { it.returnType == type }
        assertTrue(builders.isNotEmpty(), "positive control: invoke")
        assertEquals(
            emptyList<String>(),
            builders.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }.map { it.toString() },
        )
    }
}
