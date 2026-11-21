// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import app.hudcompanion.BuildConfig
import app.hudcompanion.R
import java.io.File

private const val EXIT_LIMIT = 16
private const val ANR_TRACES = 2
private const val EXPORT_DIR = "logs"

/** The installed base APK file: the `sourceDir` PackageManager reports for this package (a split install has more). */
internal fun installedApk(context: Context): File {
    val flags = PackageManager.ApplicationInfoFlags.of(0)
    return File(context.packageManager.getApplicationInfo(context.packageName, flags).sourceDir)
}

/** SHA-256 of [installedApk], the same bytes-to-hex rule as `sha256sum` and the build's own check (T1.246 accept 5). */
internal fun installedApkSha256(context: Context): String = sha256Hex(installedApk(context))

/** What the About screen shows, read from the installed package. */
internal fun installedFacts(context: Context): AboutFacts {
    val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
    val info = context.packageManager.getPackageInfo(context.packageName, flags)
    val signers =
        info.signingInfo
            ?.apkContentsSigners
            .orEmpty()
            .map { sha256Hex(it.toByteArray()) }
    return AboutFacts(
        info.versionName.orEmpty(),
        info.longVersionCode,
        installedApkSha256(context),
        signers,
        BuildConfig.PINNED_SIGNER_SHA256,
    )
}

/** The bundle of this device and app, from typed fields only (see [buildBundle]). */
internal fun collectBundle(context: Context): String {
    val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
    val manager = context.getSystemService(ActivityManager::class.java)
    // newest first: only the 2 newest ANR traces are opened, each read through AnrTrace.framesOf (capped, closed)
    var traces = 0
    val exits =
        manager.getHistoricalProcessExitReasons(context.packageName, 0, EXIT_LIMIT).map { x ->
            val traced = x.reason == ApplicationExitInfo.REASON_ANR && traces++ < ANR_TRACES
            val frames = if (traced) AnrTrace.framesOf { x.traceInputStream } else emptyList()
            ExitRecord(x.timestamp, x.reason, x.importance, x.description, frames)
        }
    val strongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
    return buildBundle(
        BundleFacts(
            BundleApp(info.versionName.orEmpty(), info.longVersionCode),
            BundleDevice(Build.MODEL, Build.VERSION.SDK_INT, strongBox),
            exits,
            LogRing(File(context.filesDir, RING_FILE)).events(),
            app.hudcompanion.service.DropRing
                .of(context)
                .lines(),
        ),
        System.currentTimeMillis(),
    )
}

/**
 * Writes the export to app-private cache (one file, older ones removed) and opens the share sheet on it. Spec B-76: a
 * zip of the log bundle and the glasses event log `files/glasses-log.jsonl` ([writeLogZip]).
 */
internal fun shareLogBundle(context: Context) {
    val dir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
    dir.listFiles().orEmpty().forEach { it.delete() }
    val file = File(dir, "wayfinch-log-${System.currentTimeMillis()}.zip")
    val glassesLog = File(context.filesDir, app.hudcompanion.service.JsonLogFile.FILE_NAME)
    writeLogZip(file.outputStream(), collectBundle(context), glassesLog)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.logexport", file)
    val send =
        Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri("", uri)
    context.startActivity(Intent.createChooser(send, context.getString(R.string.about_export_title)))
}
