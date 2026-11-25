// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import app.hudcompanion.notifications.PhoneNotificationListener
import org.w3c.dom.Document
import org.w3c.dom.Element

/**
 * Checks over the merged release manifest of :app. Each returns its violations (empty = pass) so the tests can run it
 * on the real manifest and on planted negatives.
 */
internal object ManifestRules {
    private val COMPONENTS = listOf("activity", "activity-alias", "service", "receiver", "provider")
    private val DECLARATIONS = listOf("permission", "permission-tree", "permission-group")
    private const val MAIN = "android.intent.action.MAIN"
    private const val LAUNCHER = "android.intent.category.LAUNCHER"
    private const val LINK_SERVICE = "app.hudcompanion.service.LinkService"
    private const val LISTENER = PhoneNotificationListener.NAME
    private const val LISTENER_BIND = "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"
    private const val LISTENER_ACTION = "android.service.notification.NotificationListenerService"
    private const val VIEW = "android.intent.action.VIEW"
    private val ENROLL_CATEGORIES = setOf("android.intent.category.DEFAULT", "android.intent.category.BROWSABLE")

    /** Never allowed, whatever the allowlist file says (SAT-PL-09). */
    val DENIED_PERMISSIONS =
        setOf(
            "android.permission.CAMERA",
            "android.permission.SYSTEM_ALERT_WINDOW",
            "android.permission.QUERY_ALL_PACKAGES",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.MANAGE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.READ_LOGS",
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            // M45c (SAT-PL-80): the link service is connectedDevice only. dataSync has the 6 h limit, the others are
            // wrong for a companion link; the camera, location and media-projection types need denied data anyway.
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
            "android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED",
            "android.permission.FOREGROUND_SERVICE_LOCATION",
            "android.permission.FOREGROUND_SERVICE_CAMERA",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
            "android.permission.FOREGROUND_SERVICE_PHONE_CALL",
            // the dictation records only while the chat is on screen: a microphone service needs a visible rule change
            "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            "android.permission.SCHEDULE_EXACT_ALARM",
            "android.permission.USE_EXACT_ALARM",
        )
    private val DENIED_BINDS =
        setOf(
            "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            "android.permission.BIND_DREAM_SERVICE",
        )
    private val DENIED_ACTIONS =
        setOf(
            "android.service.notification.NotificationListenerService",
            "android.service.dreams.DreamService",
            "android.accessibilityservice.AccessibilityService",
        )

    private fun Document.application(): Element = all("application").single()

    private fun Document.components(): List<Element> = COMPONENTS.flatMap { all(it) }

    private fun Element.name(): String = android("name") ?: "<no name>"

    private fun Element.filters(): List<Element> = children("intent-filter")

    private fun Element.values(tag: String): List<String> = children(tag).map { it.android("name").orEmpty() }

    private fun Element.isExported(): Boolean =
        android("exported") == "true" || (android("exported") == null && filters().isNotEmpty())

    private fun isLauncher(e: Element): Boolean {
        val f = e.filters().singleOrNull() ?: return false
        return e.tagName == "activity" && e.name().endsWith(".MainActivity") && f.values("action") == listOf(MAIN) &&
            f.values("category") == listOf(LAUNCHER) && f.children("data").isEmpty()
    }

    private fun isEnrollLink(e: Element): Boolean {
        val f = e.filters().singleOrNull()
        val data = f?.children("data")?.singleOrNull()
        return f != null && data != null && e.tagName == "activity" &&
            e.name().endsWith(".enroll.EnrollActivity") && hasEnrollFilter(f) && hasEnrollData(data)
    }

    private fun hasEnrollFilter(f: Element): Boolean =
        f.values("action") == listOf(VIEW) &&
            f.values("category").toSet() == ENROLL_CATEGORIES && f.values("category").size == 2 &&
            !f.hasAttributeNS(ANDROID_NS, "autoVerify")

    private fun hasEnrollData(data: Element): Boolean {
        val attrs = (0 until data.attributes.length).map { data.attributes.item(it).localName }.toSet()
        return attrs == setOf("scheme", "host") && data.android("scheme") == "wayfinch" &&
            data.android("host") == "enroll"
    }

    /** SAT-PL-01: exactly MainActivity (launcher) and EnrollActivity (wayfinch://enroll) are exported. */
    fun exported(doc: Document): List<String> {
        val exported = doc.components().filter { it.isExported() }
        val bad =
            exported
                .filterNot { isLauncher(it) || isEnrollLink(it) }
                .map { "exported ${it.tagName} ${it.name()}" }
        val launchers = exported.count { isLauncher(it) }
        val enroll = exported.count { isEnrollLink(it) }
        val missing =
            listOfNotNull(
                "MainActivity (MAIN/LAUNCHER) is not exported exactly once".takeIf { launchers != 1 },
                "EnrollActivity (wayfinch://enroll) is not exported exactly once".takeIf { enroll != 1 },
            )
        return bad + missing
    }

    /** SAT-PL-02: no other activity has an intent filter; one provider only, [RECEIVED_PROVIDER] (SAT-ATT-19). */
    fun filtersAndProviders(doc: Document): List<String> {
        val activities = doc.all("activity") + doc.all("activity-alias")
        val filtered = activities.filter { it.filters().isNotEmpty() && !isLauncher(it) && !isEnrollLink(it) }
        return filtered.map { "intent filter on ${it.name()}" } + providerProblems(doc.all("provider"))
    }

    /** The received files' provider of the release APK (attachments). */
    const val RECEIVED_PROVIDER = "app.hudcompanion.conversation.ReceivedFileProvider"
    private const val PATHS_KEY = "android.support.FILE_PROVIDER_PATHS"
    private const val PATHS_RES = "@xml/received_files"

    /**
     * Exactly one provider: [RECEIVED_PROVIDER], `exported="false"`, `grantUriPermissions="true"`, no own process,
     * no intent filter, and its one meta-data naming [PATHS_RES]; any other provider is a finding.
     */
    private fun providerProblems(providers: List<Element>): List<String> {
        val others = providers.filter { it.name() != RECEIVED_PROVIDER }.map { "provider ${it.name()}" }
        val ours = providers.singleOrNull { it.name() == RECEIVED_PROVIDER }
        if (ours == null) return others + "no single $RECEIVED_PROVIDER"
        val meta = ours.children("meta-data").singleOrNull()
        val paths = meta != null && meta.android("name") == PATHS_KEY && meta.android("resource") == PATHS_RES
        val grant = ours.android("grantUriPermissions") == "true"
        return others +
            listOfNotNull(
                "received provider is not exported=\"false\"".takeIf { ours.android("exported") != "false" },
                "received provider grantUriPermissions is not true".takeUnless { grant },
                "own process for the received provider".takeIf { ours.android("process") != null },
                "intent filter on the received provider".takeIf { ours.filters().isNotEmpty() },
                "received provider paths are not $PATHS_RES alone".takeIf { !paths || ours.children().size != 1 },
            )
    }

    /** SAT-ATT-19 / -35: the provider's paths [text] name one entry, the `cache-path` `received/`, nothing else. */
    fun receivedPaths(text: String): List<String> {
        val entries = parseXml(text).documentElement.children()
        val one = entries.singleOrNull()
        val ok = one != null && one.tagName == "cache-path" && one.getAttribute("path") == "received/"
        val tags = entries.map { it.tagName }
        return listOfNotNull("received paths are not exactly cache-path received/: $tags".takeUnless { ok })
    }

    /**
     * SAT-PL-03: empty task affinity on the application and no other affinity on any activity (SEC T1.382a S-4); no
     * task reparenting anywhere; no activity that opens or joins tasks by itself (`launchMode` singleTask,
     * singleInstance or singleInstancePerTask, any `documentLaunchMode` but none).
     */
    fun taskAffinity(doc: Document): List<String> {
        val app = doc.application()
        val affinity =
            listOfNotNull(
                "application taskAffinity is not \"\"".takeIf { app.android("taskAffinity") != "" },
            )
        val reparent = (listOf(app) + doc.components()).filter { it.android("allowTaskReparenting") == "true" }
        val activities = doc.all("activity") + doc.all("activity-alias")
        val own =
            activities.filter { !it.android("taskAffinity").isNullOrEmpty() }.map { "taskAffinity on ${it.name()}" }
        val modes =
            activities.filter {
                it.android("launchMode") in TASK_LAUNCH_MODES || it.android("documentLaunchMode") !in DOCUMENT_MODES_OK
            }
        return affinity + own + reparent.map { "allowTaskReparenting on ${it.name()}" } +
            modes.map { "task launch mode on ${it.name()}" }
    }

    private val TASK_LAUNCH_MODES = setOf("singleTask", "singleInstance", "singleInstancePerTask")
    private val DOCUMENT_MODES_OK = setOf(null, "none")

    /** SAT-PL-04 (manifest part): the config is referenced; cleartext is never switched on. */
    fun networkConfig(doc: Document): List<String> {
        val app = doc.application()
        return listOfNotNull(
            "networkSecurityConfig is not @xml/network_security_config"
                .takeIf { app.android("networkSecurityConfig") != "@xml/network_security_config" },
            "usesCleartextTraffic is true".takeIf { app.android("usesCleartextTraffic") == "true" },
        )
    }

    /** SAT-PL-06 (manifest part): backups off and both rule files referenced. */
    fun backup(doc: Document): List<String> {
        val app = doc.application()
        return listOfNotNull(
            "allowBackup is not false".takeIf { app.android("allowBackup") != "false" },
            "dataExtractionRules is not @xml/data_extraction_rules"
                .takeIf { app.android("dataExtractionRules") != "@xml/data_extraction_rules" },
            "fullBackupContent is not @xml/backup_rules"
                .takeIf { app.android("fullBackupContent") != "@xml/backup_rules" },
            "backupAgent is set".takeIf { app.android("backupAgent") != null },
        )
    }

    /** SAT-PL-07 (manifest part): the release manifest is not debuggable. */
    fun debuggable(doc: Document): List<String> =
        listOfNotNull("application is debuggable".takeIf { doc.application().android("debuggable") == "true" })

    /**
     * SAT-PL-07 (minSdk part): the release manifest keeps minSdk and targetSdk [sdk]; the test-only override
     * (`-PtestMinSdk`) reaches the debug build type only.
     */
    fun sdkLevels(
        doc: Document,
        sdk: Int,
    ): List<String> {
        val usesSdk = doc.all("uses-sdk").singleOrNull() ?: return listOf("no single <uses-sdk>")
        return listOf("minSdkVersion", "targetSdkVersion")
            .filter { usesSdk.android(it) != "$sdk" }
            .map { "$it is ${usesSdk.android(it)}, not $sdk" }
    }

    /** Class names of the application and of every component except aliases, for the check that each one exists. */
    fun classNames(doc: Document): List<String> =
        listOf(doc.application()).mapNotNull { it.android("name") } +
            doc.components().filter { it.tagName != "activity-alias" }.map { it.name() }

    /**
     * SAT-PL-80 (manifest part, M45c): the one service besides the notification listener is `.service.LinkService`,
     * declared `exported="false"`, with no intent filter and no own process, and of the type `connectedDevice` only
     * (a CDM presence service, T1.268, comes with its own rule). The listener is checked by [notificationListener].
     */
    fun services(doc: Document): List<String> {
        val services = doc.all("service").filterNot { it.name() == LISTENER }
        val bad =
            services.flatMap { s ->
                listOfNotNull(
                    "service ${s.name()} is not exported=\"false\"".takeIf { s.android("exported") != "false" },
                    "intent filter on service ${s.name()}".takeIf { s.filters().isNotEmpty() },
                    "own process for service ${s.name()}".takeIf { s.android("process") != null },
                    "service ${s.name()} type is not connectedDevice only"
                        .takeIf { s.android("foregroundServiceType") != "connectedDevice" },
                    "other service ${s.name()}".takeIf { s.name() != LINK_SERVICE },
                )
            }
        val once = services.count { it.name() == LINK_SERVICE } == 1
        return bad + listOfNotNull("$LINK_SERVICE not declared exactly once".takeUnless { once }) +
            notificationListener(doc)
    }

    /**
     * The notification listener rule (spec notification-forwarding §3 L1): the class of `:notifications` is declared
     * once, guarded by the bind permission, with exactly one intent filter holding only the listener action (no
     * category, no data), no own process, no service type, `enabled="false"` (on at run time only while the master
     * switch is on) and `exported="false"`; no other service carries the bind permission or the listener action.
     */
    fun notificationListener(doc: Document): List<String> {
        val services = doc.all("service")
        val listeners = services.filter { it.name() == LISTENER }
        val others =
            services
                .filter { it.name() != LISTENER && it.isListenerLike() }
                .map { "second notification listener ${it.name()}" }
        val one = listeners.singleOrNull() ?: return others + "$LISTENER not declared exactly once"
        return others + listenerProblems(one)
    }

    private fun Element.isListenerLike(): Boolean =
        android("permission") == LISTENER_BIND || filters().any { LISTENER_ACTION in it.values("action") }

    private fun listenerProblems(s: Element): List<String> {
        val filter = s.filters().singleOrNull()
        val filterOk =
            filter != null && filter.values("action") == listOf(LISTENER_ACTION) && filter.children().size == 1
        return listOfNotNull(
            "listener permission is not the bind permission".takeIf { s.android("permission") != LISTENER_BIND },
            "listener filter is not exactly the listener action".takeIf { !filterOk },
            "own process for the listener".takeIf { s.android("process") != null },
            "listener has a service type".takeIf { s.android("foregroundServiceType") != null },
            "listener is not enabled=\"false\"".takeIf { s.android("enabled") != "false" },
            "listener is not exported=\"false\"".takeIf { s.android("exported") != "false" },
        )
    }

    /**
     * `<queries>` (spec notification-forwarding §3 L2): exactly one `<intent>` with the action MAIN and the category
     * LAUNCHER (the app list of the Notifications page), no `<package>`, no `<provider>`, nothing else.
     */
    fun queries(doc: Document): List<String> {
        val entries = doc.all("queries").flatMap { it.children() }
        val launcher =
            entries.singleOrNull()?.takeIf { it.tagName == "intent" }?.let { intent ->
                intent.values("action") == listOf(MAIN) && intent.values("category") == listOf(LAUNCHER) &&
                    intent.children().size == 2
            } == true
        return listOfNotNull(
            "queries is not exactly one MAIN/LAUNCHER intent: ${entries.map { it.tagName }}".takeUnless { launcher },
        )
    }

    /** SAT-PL-08: nothing runs before the first unlock or keeps data in device-protected storage. */
    fun directBoot(doc: Document): List<String> =
        (listOf(doc.application()) + doc.components()).flatMap { e ->
            listOf("directBootAware", "defaultToDeviceProtectedStorage")
                .filter { e.android(it) == "true" }
                .map { "$it on ${e.tagName} ${e.name()}" }
        }

    /**
     * SAT-PL-09: the requested permissions equal the allowlist; the app declares no permission of its own (a library
     * that adds a `<permission>` fails); denied permissions, binds and services are absent. The one exemption from the
     * denied binds and actions is the notification listener of `:notifications`, and only while it passes
     * [notificationListener].
     */
    fun permissions(
        doc: Document,
        allowlist: Set<String>,
    ): List<String> {
        val requested = (doc.all("uses-permission") + doc.all("uses-permission-sdk-23")).map { it.name() }.toSet()
        val declared = DECLARATIONS.flatMap { tag -> doc.all(tag).map { "declared $tag ${it.name()}" } }
        val exempt = notificationListener(doc).isEmpty()
        val services = doc.all("service").filterNot { exempt && it.name() == LISTENER }
        return (requested - allowlist).map { "permission not on the allowlist: $it" } +
            (allowlist - requested).map { "allowlisted permission missing: $it" } + declared +
            (requested + allowlist).filter { it in DENIED_PERMISSIONS }.map { "denied permission: $it" } +
            services.filter { it.android("permission") in DENIED_BINDS }.map { "denied bind on ${it.name()}" } +
            services
                .filter { s -> s.filters().any { f -> f.values("action").any { it in DENIED_ACTIONS } } }
                .map { "denied service ${it.name()}" }
    }
}
