// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Looper
import app.hudcompanion.hermeslink.enroll.EnrolEntry
import app.hudcompanion.hermeslink.enroll.LinkLog
import app.hudcompanion.hermeslink.link.files.FileDownloader
import app.hudcompanion.hermeslink.link.files.FileUploader
import app.hudcompanion.hermeslink.link.files.ReceivedFiles
import app.hudcompanion.hermeslink.link.files.UploadSettings
import app.hudcompanion.hermeslink.link.files.filesDownloader
import app.hudcompanion.hermeslink.link.files.filesUploader
import app.hudcompanion.hermeslink.link.session.HelloInfo
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.KeystoreIdentity
import app.hudcompanion.hermeslink.link.tls.LinkClientFactory
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import app.hudcompanion.hermeslink.link.tls.LinkPlanner
import app.hudcompanion.protocol.generated.HelloGlasses
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.concurrent.atomic.AtomicInteger

/**
 * The one product-side owner of the process's [HermesLink] (T1.339), built once per process from the application
 * context like [EnrolEntry.get]. It takes the identity stores, the revoke wiring and the device keys of
 * `EnrolEntry.get(app)` and builds none of its own. The link is built only from the enrolled identity: the active
 * Keystore alias (read at every `start()`, [KeystoreIdentity]), the origin and pins of the stored trust record (through
 * the planner) and the stored token; nothing is compiled in and there is no fallback (SEC R1). [link] is null before
 * enrolment, in a debuggable build (SEC R4: a real enrolment belongs on the non-debuggable prototype variant), while
 * the revoked flag is set, and after the link reached `REVOKED` until a new identity is installed (SEC R5). The rules
 * live in [LinkOwner]. The owner collects nothing: the caller is the one collector (SEC R2). The step-1 hook of a
 * dropped link stays registered (`RevocationSequence.register` only adds): it is a `stop()` on a stopped link.
 * SF-11 (`start()` again after `REVOKED` with `PERSIST_FAILED`): no retry in this process; T1.25 owns that duty.
 * `hello`: `appVersion` is the installed package's version name; no glasses are connected here, so `glasses` and
 * `manifestHash` are the fixed [NO_GLASSES] and [NO_MANIFEST] (not secrets). Log lines go to the log of
 * `EnrolEntry.get(app)`, the app logger `AppLog` (T1.338), and are fixed tokens only (SEC R6).
 */
public class LinkEntry internal constructor(
    private val app: Context,
    private val enrol: EnrolEntry,
    seams: Seams,
) {
    /** The test seam: the log, the timing and the debuggable flag of the build under test. */
    internal data class Seams(
        val log: LinkLog,
        val timing: LinkTiming,
        val debuggable: Boolean,
    )

    private val log = seams.log
    private val timing = seams.timing
    private val identity = KeystoreIdentity({ enrol.keys.activeAlias() })
    private val planner by lazy { LinkPlanner(LinkClientFactory(), Clock.systemUTC()::instant) }
    private val scope = CoroutineScope(SupervisorJob() + timing.dispatcher)

    private val owner =
        LinkOwner(
            OwnerPorts(
                offMain = { !Looper.getMainLooper().isCurrentThread },
                debuggable = seams.debuggable,
                alias = { enrol.keys.activeAlias() },
                token = { enrol.identity.tokens.load() },
                trust = { enrol.identity.serverTrust.load() },
                revoked = { enrol.revoke.flag.isSet() },
                startupCheck = { enrol.startupCheck() },
                log = log::line,
                swapping = { enrol.swapRecord.read() != null },
            ),
            OwnerHooks(
                build = { HermesLink(parts(), timing).also { builds.incrementAndGet() } },
                stop = HermesLink::stop,
                isRevoked = { it.state.value.state == LinkState.REVOKED },
                onRevoked = { link, drop ->
                    scope.launch {
                        link.state.first { it.state == LinkState.REVOKED }
                        drop()
                    }
                },
            ),
        )

    init {
        // SEC-SPEC-02: before `install` retires the old key; T1.376a QA I-1: its later revocation signals are stale
        enrol.swapLinks.onStop { owner.retire { it.stop(retire = true) } }
    }

    /**
     * The one link of the process, or null (see the class). Off the main thread only: it throws
     * `IllegalStateException` on the main thread before it reads anything. A null is read again at the next call.
     */
    public fun link(): HermesLink? = owner.link()

    /**
     * SEC-SPEC-02: [action] runs after a re-enrolment swap finished, on the enrolment's thread. The link of the old
     * key was stopped and dropped before the swap retired that key; a holder of it calls [link] again (off the main
     * thread) to get the link of the new key.
     */
    public fun onSwapped(action: () -> Unit) {
        enrol.swapLinks.onStarted(action)
    }

    /**
     * The `/files/` uploader of the process's link now: its mTLS plan over the same stores, or null while [link] gives
     * no link (its rules: enrolled, not debuggable, not revoked) or the stores give no connectable plan. Off the main
     * thread only (it reads the stores).
     */
    public fun uploader(settings: UploadSettings = UploadSettings()): FileUploader? =
        owner.link()?.let { filesUploader(parts().source, settings) }

    /** The `/files/<fileId>` downloader into [received] over the same plan as [uploader]; null as there. Off main. */
    public fun downloader(received: ReceivedFiles): FileDownloader? =
        owner.link()?.let { filesDownloader(parts().source, received) }

    private fun parts(): LinkParts {
        val stores = enrol.identity
        val inputs = { LinkInputs(stores.serverTrust.load(), stores.tokens.load(), identity.read()) }
        return LinkParts(LinkSource(inputs, planner), enrol.revoke, hello(), SessionLog(log::line))
    }

    private fun hello(): HelloInfo {
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
        return HelloInfo(version ?: NO_VERSION, NO_MANIFEST, NO_GLASSES)
    }

    public companion object {
        internal const val NO_VERSION: String = "0.0.0"
        internal const val NO_MANIFEST: String = "none"
        internal val NO_GLASSES: HelloGlasses = HelloGlasses("none", "none")

        /** The count seam: every [HermesLink] an owner of this process built. */
        internal val builds: AtomicInteger = AtomicInteger()

        private val lock = Any()

        @Volatile
        private var process: LinkEntry? = null

        /** The owner of this process, built on the first call from `context.applicationContext`. */
        public fun get(context: Context): LinkEntry =
            process ?: synchronized(lock) {
                process ?: build(context.applicationContext).also { process = it }
            }

        private fun build(app: Context): LinkEntry {
            val debuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            val enrol = EnrolEntry.get(app)
            return LinkEntry(app, enrol, Seams(enrol.log, LinkTiming(), debuggable))
        }
    }
}
