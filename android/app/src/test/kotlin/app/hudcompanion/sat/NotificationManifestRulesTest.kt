// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import app.hudcompanion.notifications.PhoneNotificationListener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Document

/**
 * The notification listener and the `<queries>` of the merged release manifest (spec notification-forwarding §3 L1,
 * L2; SAT-PL-E5): the real manifest passes [ManifestRules.notificationListener], [ManifestRules.queries],
 * [ManifestRules.services] and [ManifestRules.permissions]; each planted negative (the real manifest with one change)
 * fails.
 */
class NotificationManifestRulesTest {
    private val text = mergedManifest()
    private val allowlist: Set<String> =
        checkNotNull(javaClass.getResource("/sat/permission-allowlist.txt"))
            .readText()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toSet()

    /** The listener element of the merged manifest, whatever its attribute order. */
    private val listenerElement =
        Regex("""<service\b[^>]*"${Regex.escape(LISTENER)}"[^>]*>.*?</service>""", RegexOption.DOT_MATCHES_ALL)

    private val queriesElement = Regex("""<queries>.*?</queries>""", RegexOption.DOT_MATCHES_ALL)

    private val good =
        "<service android:name=\"$LISTENER\" android:enabled=\"false\" android:exported=\"false\" " +
            "android:permission=\"$BIND\">"

    private fun listener(
        open: String = good,
        filter: String = "<intent-filter><action android:name=\"$ACTION\"/></intent-filter>",
    ) = "$open$filter</service>"

    /** The real manifest with its one listener element replaced by [xml] (empty: removed). */
    private fun withListener(xml: String): String {
        check(listenerElement.findAll(text).count() == 1) { "planted negative needs exactly one listener element" }
        return text.replace(listenerElement, xml)
    }

    private fun withQueries(xml: String): String {
        check(queriesElement.findAll(text).count() == 1) { "planted negative needs exactly one queries element" }
        return text.replace(queriesElement, xml)
    }

    private fun broken(planted: String): Boolean {
        val doc = parseXml(planted)
        return ManifestRules.notificationListener(doc).isNotEmpty() && ManifestRules.services(doc).isNotEmpty() &&
            ManifestRules.permissions(doc, allowlist).isNotEmpty()
    }

    private fun pass(rule: (Document) -> List<String>) = assertEquals(emptyList<String>(), rule(parseXml(text)))

    @Test
    fun `the merged manifest declares the one listener as the rule asks`() {
        assertEquals(PhoneNotificationListener::class.java.name, LISTENER)
        pass(ManifestRules::notificationListener)
        pass(ManifestRules::services)
        assertEquals(emptyList<String>(), ManifestRules.permissions(parseXml(text), allowlist))
        assertEquals(emptyList<String>(), ManifestRules.permissions(parseXml(withListener(listener())), allowlist))
    }

    @Test
    fun `a second, unguarded, widened, enabled, exported or own-process listener fails`() {
        val other = listener().replace(LISTENER, "app.hudcompanion.service.OtherListener")
        val planted =
            listOf(
                withListener(listener() + listener()),
                withListener(listener() + other),
                withListener(other),
                withListener(listener(good.replace(" android:permission=\"$BIND\"", ""))),
                withListener(listener(good.replace(BIND, "android.permission.INTERNET"))),
                withListener(listener(good.replace("enabled=\"false\"", "enabled=\"true\""))),
                withListener(listener(good.replace(" android:enabled=\"false\"", ""))),
                withListener(listener(good.replace("exported=\"false\"", "exported=\"true\""))),
                withListener(listener(good.replace("<service", "<service android:process=\":n\""))),
                withListener(listener(good.replace("<service", "<service android:foregroundServiceType=\"dataSync\""))),
            )
        planted.forEachIndexed { i, xml -> assertTrue(broken(xml), "planted listener $i passed") }
        val removed = parseXml(withListener(""))
        assertTrue(ManifestRules.notificationListener(removed).isNotEmpty(), "a missing listener passed")
        assertTrue(ManifestRules.services(removed).isNotEmpty(), "a missing listener passed the services rule")
    }

    @Test
    fun `an extra filter, action, category or data on the listener fails`() {
        val action = "<action android:name=\"$ACTION\"/>"
        val filters =
            listOf(
                "<intent-filter>$action</intent-filter><intent-filter>$action</intent-filter>",
                "<intent-filter>$action<action android:name=\"x.OTHER\"/></intent-filter>",
                "<intent-filter>$action<category android:name=\"android.intent.category.DEFAULT\"/></intent-filter>",
                "<intent-filter>$action<data android:scheme=\"x\"/></intent-filter>",
                "<intent-filter><action android:name=\"x.OTHER\"/></intent-filter>",
                "",
            )
        filters.forEach { f -> assertTrue(broken(withListener(listener(filter = f))), "planted filter passed: $f") }
    }

    @Test
    fun `queries holds only the launcher intent and QUERY_ALL_PACKAGES stays denied`() {
        pass(ManifestRules::queries)
        val launcher =
            "<intent><action android:name=\"android.intent.action.MAIN\"/>" +
                "<category android:name=\"android.intent.category.LAUNCHER\"/></intent>"
        val planted =
            listOf(
                "<queries>$launcher<package android:name=\"org.example.app\"/></queries>",
                "<queries>$launcher<intent><action android:name=\"android.intent.action.SEND\"/></intent></queries>",
                "<queries>$launcher<provider android:authorities=\"org.example.p\"/></queries>",
                "<queries><intent><action android:name=\"android.intent.action.MAIN\"/></intent></queries>",
                "<queries>${launcher.replace("</intent>", "<data android:scheme=\"x\"/></intent>")}</queries>",
                "",
            )
        planted.forEach { q ->
            assertTrue(ManifestRules.queries(parseXml(withQueries(q))).isNotEmpty(), "planted queries passed: $q")
        }
        val all = "android.permission.QUERY_ALL_PACKAGES"
        val requested = text.plant("</manifest>", "<uses-permission android:name=\"$all\"/></manifest>")
        assertTrue(ManifestRules.permissions(parseXml(requested), allowlist + all).isNotEmpty())
    }
}

private const val LISTENER = PhoneNotificationListener.NAME
private const val BIND = "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"
private const val ACTION = "android.service.notification.NotificationListenerService"
