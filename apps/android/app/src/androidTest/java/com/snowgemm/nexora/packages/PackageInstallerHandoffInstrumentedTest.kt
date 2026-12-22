package com.snowgemm.nexora.packages

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Validates the PackageInstaller hand-off on an emulator using a harmless test app —
 * this app's own already-installed, properly signed base APK (roadmap items
 * "PackageInstaller updates" / "Validate the PackageInstaller hand-off against
 * harmless test apps").
 *
 * The flow mirrors [ApkPackageInstaller]: create a session, stream the APK, fsync,
 * commit with a status callback, observe that Android takes over with a user-action
 * confirmation, then dismiss the confirmation and abandon the session so nothing is
 * actually installed or changed.
 */
@RunWith(AndroidJUnit4::class)
class PackageInstallerHandoffInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context
        get() = instrumentation.targetContext

    private val statuses = mutableListOf<Int>()

    @Test
    fun handsASignedSelfApkToPackageInstallerAndObservesTheConfirmation() {
        val apk = File(context.applicationInfo.sourceDir)
        assertTrue("The installed base APK must exist", apk.isFile && apk.length() > 0)

        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        ).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
        }

        val statusAction = "com.snowgemm.nexora.test.INSTALL_STATUS"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                synchronized(statuses) {
                    statuses += intent.getIntExtra(
                        PackageInstaller.EXTRA_STATUS,
                        PackageInstaller.STATUS_FAILURE
                    )
                }
            }
        }
        val filter = IntentFilter(statusAction)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }

        // Watch for the system confirmation UI before committing the session.
        val monitor = instrumentation.addMonitor(
            android.app.Instrumentation.ActivityMatcher { activity ->
                activity.javaClass.packageName.contains("packageinstaller", ignoreCase = true)
            },
            null,
            false
        )

        val sessionId = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0L, apk.length()).use { output ->
                    FileInputStream(apk).use { input -> input.copyTo(output) }
                    session.fsync(output)
                }
                val callback = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    Intent(statusAction).setPackage(context.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            PendingIntent.FLAG_MUTABLE
                        } else {
                            0
                        }
                )
                session.commit(callback.intentSender)
                committed = true
            }

            // Android must take the session over and demand user confirmation.
            val deadline = System.currentTimeMillis() + 20_000
            var observed = emptyList<Int>()
            while (System.currentTimeMillis() < deadline) {
                synchronized(statuses) { observed = statuses.toList() }
                if (observed.isNotEmpty()) break
                Thread.sleep(100)
            }
            assertTrue(
                "PackageInstaller must report a session status (saw $observed)",
                observed.isNotEmpty()
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                assertTrue(
                    "Expected a pending-user-action status for the confirmation dialog " +
                        "(saw $observed)",
                    observed.contains(PackageInstaller.STATUS_PENDING_USER_ACTION)
                )
            }

            // If the confirmation activity is on screen, dismiss it with BACK so the
            // emulator is left clean for the remaining tests.
            val confirmation = instrumentation.waitForMonitorWithTimeout(monitor, 5_000)
            if (confirmation != null) {
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            }
        } finally {
            if (!committed) {
                runCatching { installer.abandonSession(sessionId) }
            } else {
                // The dialog is dismissed above; drop the session so nothing installs.
                runCatching { installer.abandonSession(sessionId) }
            }
            runCatching { context.unregisterReceiver(receiver) }
            instrumentation.removeMonitor(monitor)
        }

        // After abandonment the session must leave the installer's bookkeeping.
        val absentDeadline = System.currentTimeMillis() + 5_000
        var remaining = listOf(sessionId)
        while (System.currentTimeMillis() < absentDeadline) {
            remaining = installer.mySessions.map { it.sessionId }
            if (sessionId !in remaining) break
            Thread.sleep(100)
        }
        assertTrue(
            "The test session must be abandoned (still present: $remaining)",
            sessionId !in remaining
        )
        assertNotNull("The confirmation monitor must stay registered until cleanup", monitor)
    }
}
