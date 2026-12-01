package com.snowgemm.nexora.packages

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.CancellationSignal
import java.io.File
import java.io.FileInputStream
import java.io.IOException

internal class ApkInstallPermissionRequiredException :
    IOException("Allow Nexora to install apps from this source in Android settings, then select the APK set again.")

/**
 * Streams a preflighted APK set into Android PackageInstaller.
 *
 * Android remains responsible for package compatibility, signature enforcement,
 * user confirmation and the final installation result.
 */
internal class ApkPackageInstaller(context: Context) {
    private val applicationContext = context.applicationContext
    private val packageInstaller = applicationContext.packageManager.packageInstaller

    fun install(
        plan: ApkInstallSessionPlan,
        stagedFiles: List<File>,
        cancellationSignal: CancellationSignal,
        onStatus: (String) -> Unit
    ): String {
        cancellationSignal.throwIfCanceled()
        if (stagedFiles.size != plan.entries.size) {
            throw IOException("The staged APK files do not match the validated install plan.")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !applicationContext.packageManager.canRequestPackageInstalls()
        ) {
            throw ApkInstallPermissionRequiredException()
        }

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply {
                setAppPackageName(plan.packageName)
                setSize(plan.totalSizeBytes)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            }

        val sessionId = packageInstaller.createSession(params)
        var session: PackageInstaller.Session? = null
        var committed = false
        try {
            session = packageInstaller.openSession(sessionId)
            var copiedTotal = 0L

            plan.entries.forEachIndexed { index, entry ->
                cancellationSignal.throwIfCanceled()
                val source = stagedFiles.getOrNull(entry.sourceIndex)
                    ?: throw IOException("The validated APK staging file is missing.")
                if (!source.isFile || source.length() != entry.sizeBytes) {
                    throw IOException("A staged APK changed after preflight validation.")
                }

                onStatus("Adding APK ${index + 1} of ${plan.entries.size} to Android installer…")
                session.openWrite(entry.sessionName, 0L, entry.sizeBytes).use { output ->
                    FileInputStream(source).use { input ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        var copied = 0L
                        while (true) {
                            cancellationSignal.throwIfCanceled()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            copied += count
                            if (copied > entry.sizeBytes) {
                                throw IOException("An APK grew while it was copied to Android installer.")
                            }
                            output.write(buffer, 0, count)
                        }
                        if (copied != entry.sizeBytes || source.length() != entry.sizeBytes) {
                            throw IOException("An APK changed while it was copied to Android installer.")
                        }
                    }
                    session.fsync(output)
                }

                copiedTotal += entry.sizeBytes
                session.setStagingProgress(
                    (copiedTotal.toDouble() / plan.totalSizeBytes.toDouble()).toFloat()
                )
            }

            cancellationSignal.throwIfCanceled()
            onStatus("Handing the validated APK set to Android PackageInstaller…")
            val callbackIntent = Intent(applicationContext, ApkInstallStatusReceiver::class.java)
                .setAction(ApkInstallStatusContract.ACTION_INSTALL_STATUS)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
            var pendingIntentFlags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // PackageInstaller adds status and confirmation extras to this callback.
                pendingIntentFlags = pendingIntentFlags or PendingIntent.FLAG_MUTABLE
            }
            val callback = PendingIntent.getBroadcast(
                applicationContext,
                sessionId,
                callbackIntent,
                pendingIntentFlags
            )
            session.commit(callback.intentSender)
            committed = true

            return "Preflight passed for ${plan.packageName} (${plan.entries.size} APK(s), ${plan.totalSizeBytes} bytes). Android will now show its system installation confirmation."
        } catch (failure: Exception) {
            if (!committed) {
                runCatching { packageInstaller.abandonSession(sessionId) }
            }
            throw failure
        } finally {
            runCatching { session?.close() }
        }
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
    }
}
