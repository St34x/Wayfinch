// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import java.io.InputStream

/** Shared fixtures of the T1.420 ANR export QA tests, one group per acceptance id. */
@Suppress("UnnecessaryAbstractClass") // reason: the fixtures of two test classes, apart for the size limit
internal abstract class AnrExportQaRig {
    // Secret-shaped values are joined at run time (no literal in the source).
    protected val qaHost = listOf("canary", "7f3a", "example", "net").joinToString(".")
    protected val qaToken = listOf("tok", "9f8e7d6c5b4a3928", "1706").joinToString("_")
    protected val qaDevice = listOf("a1b2c3d4", "e5f60718").joinToString("")
    protected val qaCode = listOf("48", "29", "13").joinToString("")
    protected val qaIp = listOf("10", "77", "3", "41").joinToString(".")
    protected val qaUrl = "https" + "://" + qaHost + "/v1/enrol"
    protected val qaMail = "qa.user" + "@" + qaHost
    protected val qaSecrets
        get() = listOf(qaHost, qaToken, qaDevice, qaCode, qaIp, qaUrl, qaMail, QA_PRINT, QA_QUESTION)

    protected fun qaBundle(exits: List<ExitRecord>): String =
        buildBundle(
            BundleFacts(BundleApp("1.2.3", 7), BundleDevice("Pixel 8", 36, true), exits, emptyList()),
            1000L,
        )

    protected fun qaDesc(text: String?): String =
        qaBundle(listOf(ExitRecord(1L, 6, 100, text))).lines().first {
            it.startsWith("exit.0.desc=")
        }

    /** A multi-thread ANR dump as on Android 14/16: other threads before and after "main", the holder last. */
    protected fun qaDump(): List<String> =
        listOf(
            "----- pid 4242 at 2026-11-06 05:00:00.123456789+0100 -----",
            "Cmd line: app.hudcompanion $qaDevice",
            "Build fingerprint: '$QA_PRINT'",
            "ABI: 'x86_64'",
            "Build type: optimized",
            "suspend all histogram:  Sum: 1.2ms 99% C.I. 0.1ms-0.3ms Avg: 0.2ms Max: 0.4ms",
            "DALVIK THREADS (31):",
            "\"Signal Catcher\" daemon prio=10 tid=4 Runnable",
            "  | group=\"system\" sCount=0 ucsCount=0 flags=0 obj=0x13c40000 self=0xb400007a0f2d1e00",
            "  native: #00 pc 0000000000a3b4c4  /apex/com.android.art/lib64/libart.so " +
                "(art::DumpNativeStack+48) (BuildId: 1b)",
            "  at app.hudcompanion.Decoy.signal(Decoy.kt:1)",
            "",
            "\"main\" prio=5 tid=1 Blocked",
            "  | group=\"main\" sCount=1 ucsCount=0 flags=1 obj=0x72a1b2c8 self=0xb400007a0f210380",
            "  | sysTid=4242 nice=-10 cgrp=top-app sched=0/0 handle=0x7b4f5b14f8 code=$qaCode",
            "  | state=S schedstat=( 1 2 3 ) utm=50 stm=10 core=3 HZ=100 $qaToken",
            "  native: #00 pc 000000000009c8f4  /apex/com.android.runtime/lib64/bionic/libc.so " +
                "(syscall+28) (BuildId: 8a)",
            "  native: #01 pc 000000000047ae5c  /apex/com.android.art/lib64/libart.so " +
                "(art::Mutex::ExclusiveLock+140) (BuildId: 1b)",
            "  at app.hudcompanion.debug.QaBlocker.block(QaBlocker.kt:41)",
            "  - waiting to lock <0x0a1b2c3d> (a java.lang.Object) held by thread 23",
            "  at app.hudcompanion.ui.HomeViewModel.refresh(HomeViewModel.kt:77)",
            "  at android.os.Handler.dispatchMessage(Handler.java:106)",
            "  at android.os.Looper.loopOnce(Looper.java:230)",
            "  at android.os.Looper.loop(Looper.java:319)",
            "  at android.app.ActivityThread.main(ActivityThread.java:8919)",
            "  at com.android.internal.os.RuntimeInit\$MethodAndArgsCaller.run(RuntimeInit.java:578)",
            "  at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:1103)",
            "",
            "\"Binder:4242_2\" prio=5 tid=12 Native",
            "  at app.hudcompanion.Decoy.binder(Decoy.kt:2)",
            "",
            "\"OkHttp $qaUrl $qaToken $qaMail\" daemon prio=5 tid=23 Sleeping",
            "  | group=\"main\" sCount=1 ucsCount=0 flags=1 obj=0x13c40000 self=0xb400007a0f2d1e00",
            "  native: #00 pc 000000000009a5e8  /apex/com.android.runtime/lib64/bionic/libc.so " +
                "(nanosleep+8) (BuildId: 1a)",
            "  at java.lang.Thread.sleep(Thread.java:450)",
            "  - locked <0x0a1b2c3d> (a java.lang.Object)",
            "  at app.hudcompanion.service.LinkSession.hold(LinkSession.kt:140)",
            "  at app.hudcompanion.service.LinkSession\$run\$1.invoke(LinkSession.kt:99)",
            "",
            "----- end 4242 -----",
        )

    protected val qaMainFrames =
        listOf(
            "native libc.so",
            "native libart.so",
            "app.hudcompanion.debug.QaBlocker.block(QaBlocker.kt:41)",
            "app.hudcompanion.ui.HomeViewModel.refresh(HomeViewModel.kt:77)",
            "android.os.Handler.dispatchMessage(Handler.java:106)",
            "android.os.Looper.loopOnce(Looper.java:230)",
            "android.os.Looper.loop(Looper.java:319)",
            "android.app.ActivityThread.main(ActivityThread.java:8919)",
            "com.android.internal.os.RuntimeInit\$MethodAndArgsCaller.run(RuntimeInit.java:578)",
            "com.android.internal.os.ZygoteInit.main(ZygoteInit.java:1103)",
        )

    protected val qaHolderFrames =
        listOf(
            "native libc.so",
            "java.lang.Thread.sleep(Thread.java:450)",
            "app.hudcompanion.service.LinkSession.hold(LinkSession.kt:140)",
            "app.hudcompanion.service.LinkSession\$run\$1.invoke(LinkSession.kt:99)",
        )

    companion object {
        const val QA_PRINT = "google/sdk_gphone64_x86_64/emu64xa:16/BP22.250325.006/13344233:userdebug/dev-keys"
        const val QA_QUESTION = "What is the weather in Lyon tomorrow?"
    }
}

class QaStream(
    private val data: ByteArray,
) : InputStream() {
    var served = 0
    var closed = false

    override fun read(): Int = if (served >= data.size) -1 else data[served++].toInt() and 0xff

    override fun close() {
        closed = true
    }
}
