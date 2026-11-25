// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

/**
 * SAT-PL-01, -02, -03, -04 (manifest part), -06 (manifest part), -07 (manifest part), -08, -09, -80 (manifest part,
 * M45c) over the merged
 * release manifest of :app (path from Gradle; the Test task takes the release MERGED_MANIFEST artifact as an input).
 * Each rule also runs on a planted negative: the real manifest with one change, which must fail it.
 */
class ManifestSecurityTest {
    private val text = mergedManifest()
    private val allowlist: Set<String> =
        checkNotNull(javaClass.getResource("/sat/permission-allowlist.txt"))
            .readText()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toSet()

    /** compileSdk = targetSdk = minSdk of every build but a debug one with -PtestMinSdk (Android 17 only). */
    private val releaseSdk = 37

    /** The LinkService element of the merged manifest, whatever its attribute order and closing form. */
    private val linkElement =
        Regex(
            """<service\b[^>]*"app\.hudcompanion\.service\.LinkService"[^>]*?(/>|>.*?</service>)""",
            RegexOption.DOT_MATCHES_ALL,
        )

    private fun pass(rule: (Document) -> List<String>) = assertEquals(emptyList<String>(), rule(parseXml(text)))

    private fun fails(
        rule: (Document) -> List<String>,
        planted: String,
    ) = assertTrue(rule(parseXml(planted)).isNotEmpty(), "planted negative passed the rule")

    private fun withComponent(xml: String) = text.plant("</application>", "$xml</application>")

    private fun withAppAttribute(attr: String) = text.plant("<application", "<application $attr")

    @Test
    fun `SAT-PL-01 only MainActivity and EnrollActivity are exported`() {
        pass(ManifestRules::exported)
        fails(ManifestRules::exported, withComponent("<service android:name=\"x.Dummy\" android:exported=\"true\"/>"))
        fails(ManifestRules::exported, withComponent("<activity android:name=\"x.Extra\" android:exported=\"true\"/>"))
        fails(ManifestRules::exported, text.plant("android:scheme=\"wayfinch\"", "android:scheme=\"https\""))
        val withPath = text.plant("android:host=\"enroll\"", "android:host=\"enroll\" android:path=\"/x\"")
        fails(ManifestRules::exported, withPath)
    }

    @Test
    fun `SAT-PL-02 the one provider is the received files one, unexported, with read grants and its paths`() {
        val changes =
            listOf<(Element) -> Unit>(
                { it.setAttributeNS(ANDROID_NS, "android:exported", "true") },
                { it.setAttributeNS(ANDROID_NS, "android:grantUriPermissions", "false") },
                { it.setAttributeNS(ANDROID_NS, "android:process", ":files") },
                { it.children("meta-data").single().setAttributeNS(ANDROID_NS, "android:resource", "@xml/other") },
                { it.setAttributeNS(ANDROID_NS, "android:name", "androidx.core.content.FileProvider") },
            )
        changes.forEach { change ->
            val doc = parseXml(text)
            change(doc.all("provider").single())
            assertTrue(ManifestRules.filtersAndProviders(doc).isNotEmpty(), "planted provider change passed")
        }
        val second =
            "<provider android:name=\"${ManifestRules.RECEIVED_PROVIDER}\" android:authorities=\"x.q\" " +
                "android:exported=\"false\" android:grantUriPermissions=\"true\"/>"
        fails(ManifestRules::filtersAndProviders, withComponent(second))
    }

    @Test
    fun `SAT-ATT-19 the received files provider shares exactly the received dir of the cache`() {
        val paths = appXml("received_files.xml")
        assertEquals(emptyList<String>(), ManifestRules.receivedPaths(paths))
        val planted =
            listOf(
                paths.plant("</paths>", "<files-path name=\"f\" path=\"received/\" /></paths>"),
                paths.plant("<cache-path", "<files-path"),
                paths.plant("<cache-path", "<root-path"),
                paths.plant("<cache-path", "<external-cache-path"),
                paths.plant("path=\"received/\"", "path=\".\""),
                paths.plant("path=\"received/\"", "path=\"/\""),
            )
        planted.forEach { assertTrue(ManifestRules.receivedPaths(it).isNotEmpty(), "planted paths passed: $it") }
    }

    @Test
    fun `SAT-PL-02 no other intent filter and no provider`() {
        pass(ManifestRules::filtersAndProviders)
        fails(
            ManifestRules::filtersAndProviders,
            withComponent("<provider android:name=\"x.P\" android:authorities=\"x.p\" android:exported=\"false\"/>"),
        )
        fails(
            ManifestRules::filtersAndProviders,
            withComponent(
                "<activity android:name=\"x.F\" android:exported=\"false\"><intent-filter>" +
                    "<action android:name=\"x.ACTION\"/></intent-filter></activity>",
            ),
        )
    }

    @Test
    fun `SAT-PL-03 empty task affinity and no reparenting`() {
        pass(ManifestRules::taskAffinity)
        fails(ManifestRules::taskAffinity, text.plant("android:taskAffinity=\"\"", "android:taskAffinity=\"x.y\""))
        fails(ManifestRules::taskAffinity, withAppAttribute("android:allowTaskReparenting=\"true\""))
    }

    @Test
    fun `SAT-PL-03 an activity-level task affinity or a task launch mode fails - SEC T1_382a S-4`() {
        val shell = "android:name=\"app.hudcompanion.ui.ShellActivity\""
        val launcher = "android:name=\"app.hudcompanion.shell.MainActivity\""
        assertTrue(shell in text && launcher in text, "the planted activities are not in the merged manifest")
        fails(ManifestRules::taskAffinity, text.plant(shell, "$shell android:taskAffinity=\"app.hudcompanion\""))
        fails(ManifestRules::taskAffinity, text.plant(launcher, "$launcher android:taskAffinity=\"x.y\""))
        fails(ManifestRules::taskAffinity, text.plant(launcher, "$launcher android:launchMode=\"singleTask\""))
        fails(ManifestRules::taskAffinity, text.plant(shell, "$shell android:documentLaunchMode=\"always\""))
        val emptyOwn = text.plant(shell, "$shell android:taskAffinity=\"\" android:launchMode=\"singleTop\"")
        assertEquals(emptyList<String>(), ManifestRules.taskAffinity(parseXml(emptyOwn)), "an empty affinity failed")
    }

    @Test
    fun `SAT-PL-04 manifest references the network security config and never allows cleartext`() {
        pass(ManifestRules::networkConfig)
        fails(ManifestRules::networkConfig, withAppAttribute("android:usesCleartextTraffic=\"true\""))
        fails(ManifestRules::networkConfig, text.plant("@xml/network_security_config", "@xml/other_config"))
    }

    @Test
    fun `SAT-PL-06 backups off in the manifest`() {
        pass(ManifestRules::backup)
        fails(ManifestRules::backup, text.plant("android:allowBackup=\"false\"", "android:allowBackup=\"true\""))
        fails(ManifestRules::backup, text.plant("@xml/data_extraction_rules", "@xml/other_rules"))
    }

    @Test
    fun `SAT-PL-07 the release manifest is not debuggable`() {
        pass(ManifestRules::debuggable)
        fails(ManifestRules::debuggable, withAppAttribute("android:debuggable=\"true\""))
    }

    @Test
    fun `SAT-PL-07 the release manifest keeps minSdk and targetSdk 37`() {
        val rule = { doc: Document -> ManifestRules.sdkLevels(doc, releaseSdk) }
        pass(rule)
        fails(rule, text.plant("android:minSdkVersion=\"$releaseSdk\"", "android:minSdkVersion=\"36\""))
        fails(rule, text.plant("android:targetSdkVersion=\"$releaseSdk\"", "android:targetSdkVersion=\"36\""))
    }

    private fun missingClasses(doc: Document): List<String> =
        ManifestRules.classNames(doc).filter { name ->
            runCatching { Class.forName(name, false, javaClass.classLoader) }.isFailure
        }

    @Test
    fun `every class the merged manifest names exists, whatever appId is`() {
        val names = ManifestRules.classNames(parseXml(text))
        assertTrue("app.hudcompanion.shell.MainActivity" in names, "names: $names")
        assertTrue("app.hudcompanion.enroll.EnrollActivity" in names, "names: $names")
        pass(::missingClasses)
        fails(::missingClasses, withComponent("<activity android:name=\"x.Missing\" android:exported=\"false\"/>"))
    }

    @Test
    fun `SAT-PL-08 no direct boot and no device protected storage`() {
        pass(ManifestRules::directBoot)
        fails(ManifestRules::directBoot, withAppAttribute("android:defaultToDeviceProtectedStorage=\"true\""))
        val aware = withComponent("<service android:name=\"x.S\" android:directBootAware=\"true\"/>")
        fails(ManifestRules::directBoot, aware)
    }

    /** The real manifest with its one LinkService element replaced by [xml] (empty: removed). */
    private fun withLinkService(xml: String): String {
        check(linkElement.findAll(text).count() == 1) { "planted negative needs exactly one LinkService element" }
        return text.replace(linkElement, xml)
    }

    private fun linkService(
        attrs: String,
        body: String = "",
    ) = "<service android:name=\"app.hudcompanion.service.LinkService\" $attrs>$body</service>"

    @Test
    fun `SAT-PL-80 the one service is LinkService, unexported, unfiltered, connectedDevice only`() {
        pass(ManifestRules::services)
        val good = "android:exported=\"false\" android:foregroundServiceType=\"connectedDevice\""
        assertEquals(emptyList<String>(), ManifestRules.services(parseXml(withLinkService(linkService(good)))))
        fails(ManifestRules::services, withLinkService(""))
        fails(ManifestRules::services, withLinkService(linkService(good.replace("false", "true"))))
        fails(ManifestRules::services, withLinkService(linkService(good.substringAfter("\" "))))
        fails(ManifestRules::services, withLinkService(linkService("$good android:process=\":link\"")))
        fails(ManifestRules::services, withLinkService(linkService(good.replace("connectedDevice", "dataSync"))))
        fails(ManifestRules::services, withLinkService(linkService(good.replace("Device", "Device|location"))))
        fails(ManifestRules::services, withLinkService(linkService(good.substringBefore(" android:fore"))))
        val filter = "<intent-filter><action android:name=\"x.START\"/></intent-filter>"
        fails(ManifestRules::services, withLinkService(linkService(good, filter)))
        fails(ManifestRules::services, withComponent("<service android:name=\"x.Other\" $good/>"))
        fails(ManifestRules::services, withLinkService(linkService(good) + linkService(good)))
    }

    @Test
    fun `SAT-PL-09 a denied foreground-service type permission fails even when allowlisted`() {
        val sync = "android.permission.FOREGROUND_SERVICE_DATA_SYNC"
        val planted = text.plant("</manifest>", "<uses-permission android:name=\"$sync\"/></manifest>")
        assertTrue(ManifestRules.permissions(parseXml(planted), allowlist + sync).isNotEmpty())
    }

    @Test
    fun `SAT-PL-09 permissions equal the allowlist file`() {
        assertEquals(emptyList<String>(), ManifestRules.permissions(parseXml(text), allowlist))
        val camera =
            text.plant("</manifest>", "<uses-permission android:name=\"android.permission.CAMERA\"/></manifest>")
        assertTrue(ManifestRules.permissions(parseXml(camera), allowlist).isNotEmpty())
        assertTrue(ManifestRules.permissions(parseXml(camera), allowlist + "android.permission.CAMERA").isNotEmpty())
        val listener =
            withComponent(
                "<service android:name=\"x.N\" android:exported=\"false\" " +
                    "android:permission=\"android.permission.BIND_NOTIFICATION_LISTENER_SERVICE\"/>",
            )
        assertTrue(ManifestRules.permissions(parseXml(listener), allowlist).isNotEmpty())
        val declared = text.plant("</manifest>", "<permission android:name=\"x.p.GUARD\"/></manifest>")
        assertTrue(ManifestRules.permissions(parseXml(declared), allowlist).isNotEmpty())
    }
}
