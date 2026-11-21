// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import app.hudcompanion.core.revoke.RevocationHook
import app.hudcompanion.hermeslink.identity.DeviceKeys
import app.hudcompanion.hermeslink.identity.EcKeyGenerator
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.IdentityStores
import app.hudcompanion.hermeslink.identity.KeyAttempt
import app.hudcompanion.hermeslink.identity.KeyLevelPolicy
import app.hudcompanion.hermeslink.identity.KeystoreSealer
import app.hudcompanion.hermeslink.identity.SealedFile
import app.hudcompanion.hermeslink.identity.ServerTrustStore
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.revoke.registerContentWipe
import app.hudcompanion.hermeslink.link.revoke.registerIdentityWipe
import app.hudcompanion.hermeslink.log.AppLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.X509TrustManager

/**
 * The one public enrolment entry of the process (T1.23k0): [get] builds the whole enrolment graph once, from the
 * application context, and every later call returns that instance whatever `Context` it gets. It owns the one
 * [IdentityStores] (credential-encrypted: [get] only after the first unlock; the screen is an activity) and the one
 * [RevokeWiring] of the process, over [LINK_PREFS]; the in-flight marker lives alone in [ENROL_PREFS], on the
 * process gate [EnrolStartupGate.PROCESS]. The keys use the shipped [KeyLevelPolicy.HARDWARE], the client is the
 * shipped [EnrolClient] (the platform roots; pins from the parsed payload), the log is the app logger [AppLog]
 * (T1.338; 09-log, SAT-PL-09: fixed words to Logcat, in every build). Nothing of the graph is public: a caller
 * cannot pass a gate, a marker, preferences, a policy or a log. Every method blocks and throws
 * `IllegalStateException` on the main thread before it reads or writes anything.
 */
public class EnrolEntry private constructor(
    app: Context,
    generator: EcKeyGenerator?,
    internal val log: LinkLog,
    client: EnrolClient,
) {
    /**
     * The test seam (T1.23k0 rows): the key generator, the client's trust and a log of the test's choosing in place
     * of the shipped [AppLog]; the policy and graph stay shipped.
     */
    internal constructor(context: Context, generator: EcKeyGenerator, trust: X509TrustManager, log: LinkLog) :
        this(context.applicationContext, generator, log, EnrolClient(log, trust, EnrolClient.ENROL_WAIT))

    private constructor(app: Context) : this(app, null, AppLog, EnrolClient(AppLog))

    /** The identity stores of the process; a later link owner takes them from here, never building a second. */
    internal val identity: IdentityStores = IdentityStores(app, log)

    /** The revoke wiring of the process (one per preference file); a later link owner takes it from here. */
    internal val revoke: RevokeWiring =
        RevokeWiring(prefs(app, LINK_PREFS), identity.tokens, log).also { revokeBuilds.incrementAndGet() }

    internal val marker: EnrolMarker = EnrolMarker(prefs(app, ENROL_PREFS))

    /** The device keys of the process; the link owner (`LinkEntry`, T1.339) reads the active alias from here. */
    internal val keys: DeviceKeys =
        if (generator == null) {
            DeviceKeys(POLICY, log)
        } else {
            DeviceKeys(POLICY, log, generator)
        }

    init {
        // T1.371 [operator 2026-11-04]: a revocation erases the trust record and the identity aliases too
        registerIdentityWipe(revoke.sequence, identity.serverTrust::wipe, keys::wipeIdentity)
    }

    /** The commit record of a swap; the link owner hands out no link while one is on disk (SEC-SPEC-02). */
    internal val swapRecord: SwapRecord = swapRecord(app)

    /** The link side of a swap: the link owner registers its stop and restart here (SEC-SPEC-02). */
    internal val swapLinks: SwapLinks = SwapLinks()

    private val attempt =
        EnrolAttempt(
            client,
            EnrolStores(
                keys,
                identity.tokens,
                identity.serverTrust,
                revoke,
                staged(identity, log),
                swapRecord,
                swapLinks,
            ),
            marker,
            log,
        )

    private val resumeLock = Any()

    @Volatile
    private var resumed = false

    /** The guarded start-up marker check ([EnrolAttempt.startupCheck], unchanged): once per process, else null. */
    public fun startupCheck(): EnrolResult? = entered { attempt.startupCheck() }

    /**
     * Read-only (SEC S-2): true while a marker is on disk, also after the start-up check has returned; a read that
     * throws counts as true. It never clears or writes the marker and never runs the check.
     */
    public fun hasPendingMarker(): Boolean =
        entered {
            val read = caught(log, "marker_peek") { marker.read() }
            read.isFailure || read.getOrNull() != null
        }

    /**
     * "Enrolled or not" ([isEnrolled] over this process' key, token and trust stores and the revoked flag, T1.371):
     * true only for an identity that could connect; sends nothing.
     */
    public fun enrolled(): Boolean =
        entered { isEnrolled(keys, identity.tokens, identity.serverTrust, revoke.flag::isSet) }

    /**
     * The stored revoked flag (T1.371, SEC I2): true once the server revoked this device and no new enrolment has
     * cleared it. A read that throws counts as false (it may be transient; the link owner refuses on it anyway).
     */
    public fun revoked(): Boolean = entered { caught(log, "revoked_read") { revoke.flag.isSet() }.getOrDefault(false) }

    /**
     * B3 (SEC-SPEC-05, -06): true when [parsed] names another server than the stored trust record (origin OR pins,
     * [isOtherServer]); a read that throws counts as another server. Read-only, sends nothing.
     */
    public fun otherServer(parsed: EnrolmentPayload.Parsed): Boolean =
        entered { isOtherServer(caught(log, "trust_peek") { identity.serverTrust.load() }.getOrNull(), parsed) }

    /** A fresh key for one attempt ([DeviceKeys.newEnrolmentKey]); the screen may show its fingerprint first. */
    public fun newEnrolmentKey(): KeyAttempt = entered { keys.newEnrolmentKey() }

    /** One attempt for [parsed] with [key] ([EnrolAttempt.run], unchanged); may wait up to the client's send. */
    public fun run(
        parsed: EnrolmentPayload.Parsed,
        key: EnrolmentKey,
    ): EnrolResult = entered { attempt.run(parsed, key) }

    /**
     * Stops the attempt of [key] ([EnrolAttempt.stops], T1.389, E97): the running send's socket is closed and [run]
     * gives [EnrolResult.Cancelled]. Any thread (the screen's button): it neither blocks nor reads a store.
     */
    public fun cancel(key: EnrolmentKey) {
        attempt.stops.stop(key.alias)
    }

    /**
     * T1.264b (SEC S1): adds [hook] to step 5 (`WIPE_CONTENT`) of the process's revocation sequence, the one place a
     * local content store (the to-do list) is wiped; only the app's composition root calls it, once per store. It runs
     * nothing and reads nothing. A hook added after this process's start re-run missed that run: the caller asks
     * [revoked] next and wipes its store itself on true.
     */
    public fun registerContentWipe(hook: RevocationHook) {
        registerContentWipe(revoke.sequence, hook)
    }

    /**
     * Every public method: off the main thread, then (once per instance, i.e. once per process for [get]) the
     * revocation's start re-run before anything else (T1.371, SEC I1). A crash or a failed hook between the stored
     * revoked flag and the end of the wipe leaves the trust record or the revoked Keystore alias behind, and the link
     * (whose `start()` re-runs it too) is never reached while the flag is set: this re-run finishes the wipe at the
     * next process start, before any enrolment attempt can begin. A failure is logged by type and changes nothing.
     */
    private inline fun <T> entered(block: () -> T): T =
        offMain {
            if (!resumed) {
                synchronized(resumeLock) {
                    if (!resumed) caught(log, "revoke_resume") { revoke.resumeAtStart() }
                    resumed = true
                }
            }
            block()
        }

    public companion object {
        /** The marker's preference file (the marker only). */
        internal const val ENROL_PREFS: String = "hermeslink_enrol"

        /** The revoke wiring's preference file: the revoked flag, the wipe-pending flag and `link_canary`. */
        internal const val LINK_PREFS: String = "hermeslink_link"

        private val POLICY: KeyLevelPolicy = KeyLevelPolicy.HARDWARE

        /** The construction counter seam of the T1.23k0 one-instance row: every [RevokeWiring] this class built. */
        internal val revokeBuilds: AtomicInteger = AtomicInteger()

        private val lock = Any()

        @Volatile
        private var process: EnrolEntry? = null

        /** The instance of this process, built on the first call from `context.applicationContext`. */
        public fun get(context: Context): EnrolEntry =
            process ?: synchronized(lock) {
                process ?: EnrolEntry(context.applicationContext).also { process = it }
            }

        private fun prefs(
            app: Context,
            name: String,
        ): SharedPreferences = app.getSharedPreferences(name, Context.MODE_PRIVATE)

        /**
         * T1.376a: the staged token and trust of a re-enrolment swap, beside the current ones in the identity
         * directory but in their own files under their own Keystore keys, so neither a revocation's wipe nor a failed
         * attempt reaches the other side.
         */
        private fun staged(
            identity: IdentityStores,
            log: LinkLog,
        ): StagedRecords {
            fun sealed(kind: String) =
                SealedFile(File(identity.directory, "$kind.bin"), KeystoreSealer("hermeslink-$kind-key"), log, kind)
            return StagedStores(TokenStore(sealed(STAGED_TOKEN)), ServerTrustStore(sealed(STAGED_TRUST), log))
        }

        /** T1.376a: the swap's commit record, in the marker's preference file under keys of its own. */
        private fun swapRecord(app: Context): SwapRecord = PrefsSwapRecord(prefs(app, ENROL_PREFS))

        private const val STAGED_TOKEN = "token-staged"
        private const val STAGED_TRUST = "trust-staged"

        private inline fun <T> offMain(block: () -> T): T {
            check(!Looper.getMainLooper().isCurrentThread) { "enrolment runs off the main thread" }
            return block()
        }
    }
}
