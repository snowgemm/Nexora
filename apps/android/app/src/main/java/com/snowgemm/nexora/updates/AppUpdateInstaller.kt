package com.snowgemm.nexora.updates

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import com.snowgemm.nexora.packages.ApkInstallContentTransfer
import com.snowgemm.nexora.packages.ApkInstallPermissionRequiredException
import com.snowgemm.nexora.packages.ApkInstallStatusContract
import com.snowgemm.nexora.packages.ApkPackageInspector
import com.snowgemm.nexora.packages.ApkSignatureVerification

/**
 * Validates a downloaded Nexora APK against the release manifest and installed app identity,
 * then hands a single-APK update to Android PackageInstaller for user confirmation.
 */
internal class AppUpdateInstaller(context: Context) {
    private val appContext = context.applicationContext
    private val packageManager = appContext.packageManager

    fun install(update: AppUpdate, apk: File): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !packageManager.canRequestPackageInstalls()
        ) {
            throw ApkInstallPermissionRequiredException()
        }
        if (!apk.isFile || apk.length() != update.sizeBytes) {
            throw IOException("The downloaded update is missing or has an unexpected size.")
        }

        val report = ApkPackageInspector(packageManager).inspect(apk)
        if (report.packageName != appContext.packageName) {
            throw IOException("The APK package identity does not match the installed Nexora app.")
        }
        if (report.versionCode != update.versionCode.toLong() ||
            report.versionName != update.versionName
        ) {
            throw IOException("The APK version does not match the published update manifest.")
        }
        if (!report.apkSha256.equals(update.sha256, ignoreCase = true)) {
            throw IOException("The downloaded APK failed SHA-256 verification.")
        }
        if (report.signatureVerification == ApkSignatureVerification.FAILED) {
            throw IOException("Android could not verify the downloaded APK signature.")
        }

        val installed = installedPackageInfo()
        val installedVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            installed.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            installed.versionCode.toLong()
        }
        if (update.versionCode.toLong() <= installedVersionCode) {
            throw IOException("The installed Nexora version is already current or newer.")
        }

        val installedSigners = currentSignerFingerprints(installed)
        if (installedSigners.isEmpty() || report.currentSignerSha256 != installedSigners) {
            throw IOException("The update APK is not signed with the same Nexora signing certificate.")
        }

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply {
                setAppPackageName(appContext.packageName)
                setSize(update.sizeBytes)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            }
        val sessionId = packageManager.packageInstaller.createSession(params)
        var session: PackageInstaller.Session? = null
        var committed = false
        try {
            session = packageManager.packageInstaller.openSession(sessionId)
            onCopyToInstaller(session, apk, update)
            val callbackIntent = Intent(appContext, com.snowgemm.nexora.packages.ApkInstallStatusReceiver::class.java)
                .setAction(ApkInstallStatusContract.ACTION_INSTALL_STATUS)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
            var flags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                flags = flags or PendingIntent.FLAG_MUTABLE
            }
            val callback = PendingIntent.getBroadcast(
                appContext,
                sessionId,
                callbackIntent,
                flags
            )
            session.commit(callback.intentSender)
            committed = true
            return "APK đã được xác minh và chuyển cho Android Installer. Hãy xác nhận cài đặt trong hộp thoại hệ thống."
        } catch (failure: Exception) {
            if (!committed) runCatching { packageManager.packageInstaller.abandonSession(sessionId) }
            throw failure
        } finally {
            runCatching { session?.close() }
        }
    }

    private fun onCopyToInstaller(
        session: PackageInstaller.Session,
        apk: File,
        update: AppUpdate
    ) {
        session.openWrite("base.apk", 0L, update.sizeBytes).use { output ->
            FileInputStream(apk).use { input ->
                ApkInstallContentTransfer.copyAndVerify(
                    input = input,
                    output = output,
                    expectedSizeBytes = update.sizeBytes,
                    expectedSha256 = update.sha256
                )
            }
            session.fsync(output)
        }
    }

    private fun installedPackageInfo(): PackageInfo {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(
                appContext.packageName,
                PackageManager.PackageInfoFlags.of(flags.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(appContext.packageName, flags)
        }
    }

    @Suppress("DEPRECATION")
    private fun currentSignerFingerprints(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners.orEmpty().toList()
        } else {
            info.signatures.orEmpty().toList()
        }
        return signatures.mapTo(LinkedHashSet()) { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        }
    }
}
