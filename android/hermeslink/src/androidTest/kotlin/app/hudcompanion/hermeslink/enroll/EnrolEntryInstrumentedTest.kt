// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import android.os.Process
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.hermeslink.identity.EcKeyGenerator
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyAttempt
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.DeviceTlsFixture
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.mockwebserver.MockResponse
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Every key a commit to [prefs] changes, recorded by a listener this object holds (the prefs keep it weakly). */
private class KeyWatch(
    prefs: SharedPreferences,
) {
    val keys = CopyOnWriteArrayList<String>()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> keys += key ?: "<clear>" }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }
}

/**
 * T1.23k0 on the emulator: the one public enrolment facade of the process, its two preference files, the shipped key
 * policy, the main-thread refusal, the read-only S-2 marker probe and the log (no token or code at the log port, no
 * hermeslink line in Logcat). The one-instance row runs
 * first (name order), so its 8 threads race for the first build of the process.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class EnrolEntryInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val fx = DeviceTlsFixture()
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val enrolPrefs = context.getSharedPreferences(EnrolEntry.ENROL_PREFS, Context.MODE_PRIVATE)
    private val linkPrefs = context.getSharedPreferences(EnrolEntry.LINK_PREFS, Context.MODE_PRIVATE)

    @After
    fun tearDown() {
        fx.server.shutdown()
        EnrolEntry.get(context).marker.clear()
        ours().forEach(keyStore::deleteEntry)
    }

    @Test
    fun a1OneInstanceForEveryContextAndForEightThreadsAtOnce() {
        val before = EnrolEntry.revokeBuilds.get()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(THREADS)
        val wrapped = ContextWrapper(context) // stands for an activity: another Context of the same app
        val got =
            (0 until THREADS).map { i ->
                pool.submit(Callable { start.await().let { EnrolEntry.get(if (i % 2 == 0) wrapped else context) } })
            }
        start.countDown()
        val entries = got.map { it.get(WAIT_S, TimeUnit.SECONDS) }
        pool.shutdown()
        val first = entries.first()
        entries.forEach { assertSame(first, it) }
        assertSame(first, EnrolEntry.get(wrapped))
        assertSame(first, EnrolEntry.get(context.applicationContext))
        assertSame(first.revoke, EnrolEntry.get(context).revoke)
        val built = EnrolEntry.revokeBuilds.get() - before
        assertTrue("RevokeWiring built $built times", built <= 1)
    }

    @Test
    fun theMarkerGoesOnlyToTheEnrolFileAndBothFilesArePrivate() {
        val entry = EnrolEntry.get(context)
        val enrol = KeyWatch(enrolPrefs)
        val link = KeyWatch(linkPrefs)
        entry.startupCheck()
        fx.serve() // the platform roots do not trust the fixture root: refused before any request
        val result = entry.run(payload(), softwareKey())
        instrumentation.waitForIdleSync()
        assertEquals("requests ($result)", 0, fx.server.requestCount)
        assertTrue("enrol file keys ${enrol.keys}", MARKER_KEY in enrol.keys)
        assertFalse("link file keys ${link.keys}", MARKER_KEY in link.keys)
        val dir = File(context.dataDir, "shared_prefs")
        val ours = dir.listFiles().orEmpty().filter { it.name.startsWith("hermeslink_") }
        val names = ours.map { it.name }.toSet()
        assertTrue(names.toString(), "hermeslink_enrol.xml" in names)
        assertTrue(names.toString(), setOf("hermeslink_enrol.xml", "hermeslink_link.xml").containsAll(names))
        ours.forEach {
            val stat = Os.stat(it.path)
            val mode = Integer.toOctalString(stat.st_mode)
            assertEquals("${it.name} mode $mode", 0, stat.st_mode and OsConstants.S_IRWXO)
            assertEquals("${it.name} owner", Process.myUid(), stat.st_uid)
        }
    }

    @Test
    fun aKeyAtTheSoftwareLevelIsRefusedByTheShippedPolicy() {
        val levels = CopyOnWriteArrayList<Int>()
        val generator =
            EcKeyGenerator { spec ->
                KeyPairGenerator
                    .getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
                    .apply { initialize(spec) }
                    .generateKeyPair()
                    .also { levels += levelOf(it.private) }
            }
        val entry = EnrolEntry(context, generator, fx.clientTrust.trustManager, NoLinkLog)
        val attempt = entry.newEnrolmentKey()
        assumeTrue("the generator reported $levels", levels.lastOrNull() == KeyProperties.SECURITY_LEVEL_SOFTWARE)
        assertEquals(KeyAttempt.Refused(KeyLevel.SOFTWARE), attempt)
        assertEquals("requests", 0, fx.server.requestCount)
        assertEquals(emptySet<String>(), ours())
    }

    @Test
    fun everyPublicMethodOnTheMainThreadThrowsAndWritesNothing() {
        val entry = EnrolEntry.get(context)
        fx.serve()
        val payload = payload()
        val key = softwareKey()
        val enrol = KeyWatch(enrolPrefs)
        val link = KeyWatch(linkPrefs)
        val calls =
            listOf<Pair<String, () -> Any?>>(
                "startupCheck" to { entry.startupCheck() },
                "hasPendingMarker" to { entry.hasPendingMarker() },
                "revoked" to { entry.revoked() },
                "newEnrolmentKey" to { entry.newEnrolmentKey() },
                "run" to { entry.run(payload, key) },
            )
        calls.forEach { (name, call) ->
            var thrown: Throwable? = null
            instrumentation.runOnMainSync { thrown = runCatching { call() }.exceptionOrNull() }
            assertTrue("$name gave $thrown", thrown is IllegalStateException)
        }
        instrumentation.waitForIdleSync()
        assertEquals(emptyList<String>(), enrol.keys + link.keys)
        assertEquals("requests", 0, fx.server.requestCount)
        assertEquals(emptySet<String>(), ours())
    }

    @Test
    fun hasPendingMarkerSeesAKeptMarkerAfterTheFirstCheckReturnedAndNeverWrites() {
        val entry = EnrolEntry.get(context)
        assertNull(entry.startupCheck()) // no marker yet: the first check of the process, or a later one
        assertTrue(entry.marker.write(KEPT_ALIAS)) // a marker kept on disk after that check
        val enrol = KeyWatch(enrolPrefs)
        val link = KeyWatch(linkPrefs)
        assertNull(entry.startupCheck()) // the second caller: the check has already run in this process
        assertTrue(entry.hasPendingMarker())
        assertTrue(entry.hasPendingMarker())
        instrumentation.waitForIdleSync()
        assertEquals(emptyList<String>(), enrol.keys + link.keys)
        assertEquals(KEPT_ALIAS, entry.marker.read())
    }

    @Test
    fun oneRunAgainstTheServerLogsNeitherTheTokenNorTheCode() {
        fx.serve()
        fx.server.enqueue(issued())
        val seen = CopyOnWriteArrayList<String>()
        val log =
            object : LinkLog {
                override fun code(code: String) {
                    seen += code
                    NoLinkLog.code(code)
                }

                override fun line(text: String) {
                    seen += text
                    NoLinkLog.line(text)
                }
            }
        val entry = EnrolEntry(context, EcKeyGenerator { error("no key made") }, fx.clientTrust.trustManager, log)
        val run = UUID.randomUUID().toString()
        shell("log -t $SENTINEL_TAG start-$run")
        val result = entry.run(payload(), softwareKey())
        shell("log -t $SENTINEL_TAG end-$run")
        assertEquals("requests", 1, fx.server.requestCount)
        assertTrue(seen.toString(), seen.any { it.startsWith("enrol_answer status=200 outcome=ISSUED") })
        assertTrue(result.toString(), seen.any { it.startsWith("enrol_result") })
        assertFalse("token at the log port", seen.any { TOKEN in it })
        assertFalse("code at the log port", seen.any { CODE in it })
        val logcat = logcatWith("start-$run", "end-$run")
        assertFalse("a hermeslink line in logcat", Regex("""\s[VDIWEF] hermeslink\s*:""").containsMatchIn(logcat))
        assertFalse("token in logcat", TOKEN in logcat)
        assertFalse("code in logcat", CODE in logcat)
    }

    private fun payload(): EnrolmentPayload.Parsed =
        EnrolmentPayload.Parsed(fx.origin(), DeviceTlsFixture.HOST, CODE, listOf(fx.rootPin()))

    /** A throwaway software key outside the Keystore (the shipped policy refuses the emulator's own keys). */
    private fun softwareKey(): EnrolmentKey =
        EnrolmentKey(
            "hermeslink-id-t123k0-" + UUID.randomUUID().toString().take(UUID_CHARS),
            KeyLevel.SOFTWARE,
            KeyPairGenerator.getInstance("EC").apply { initialize(EC_BITS) }.generateKeyPair(),
        )

    private fun levelOf(key: PrivateKey): Int =
        KeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java).securityLevel

    private fun ours(): Set<String> =
        keyStore
            .aliases()
            .toList()
            .filter { it.startsWith("hermeslink-id-") }
            .toSet()

    private fun issued(): MockResponse {
        val pem =
            HeldCertificate
                .Builder()
                .commonName("device")
                .build()
                .certificatePem()
        val body = """{"cert":"${pem.replace("\n", "\\n")}","token":"$TOKEN","deviceId":"0123456789abcdef"}"""
        return MockResponse().setResponseCode(OK).setHeader("Content-Type", "application/json").setBody(body)
    }

    /** Runs [command] in the device shell and returns its output. */
    private fun shell(command: String): String {
        val fd = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
    }

    /** The `logcat -d` lines from the line with [start] to the line with [end], once [end] shows, at most about 5 s. */
    private fun logcatWith(
        start: String,
        end: String,
    ): String {
        repeat(LOGCAT_TRIES) {
            val text = shell("logcat -d")
            val from = text.lastIndexOf(start)
            val to = text.lastIndexOf(end)
            if (from >= 0 && to > from) return text.substring(from, to)
            Thread.sleep(LOGCAT_PAUSE_MS)
        }
        error("logcat never showed the run's two sentinel lines")
    }

    private companion object {
        const val THREADS = 8
        const val WAIT_S = 30L
        const val MARKER_KEY = "enrol_in_flight_alias"
        const val KEPT_ALIAS = "hermeslink-id-kept-t123k0"
        const val CODE = "pLaNtEdCoDeT123k0xYzAb"
        const val TOKEN = "plantedEnrolTokenT123k0_q7W"
        const val OK = 200
        const val EC_BITS = 256
        const val UUID_CHARS = 8
        const val LOGCAT_TRIES = 25
        const val LOGCAT_PAUSE_MS = 200L
        const val SENTINEL_TAG = "t123k0"
    }
}
