package com.snowgemm.nexora.packages

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

internal data class ApkInstallUiResult(
    val succeeded: Boolean,
    val message: String
)

internal object ApkInstallStatusContract {
    const val ACTION_INSTALL_STATUS = "com.snowgemm.nexora.action.INSTALL_STATUS"
    const val ACTION_INSTALL_RESULT = "com.snowgemm.nexora.action.INSTALL_RESULT"
    const val EXTRA_RESULT_SUCCESS = "com.snowgemm.nexora.extra.INSTALL_SUCCESS"
    const val EXTRA_RESULT_MESSAGE = "com.snowgemm.nexora.extra.INSTALL_MESSAGE"

    fun readResult(intent: Intent?): ApkInstallUiResult? {
        if (intent?.action != ACTION_INSTALL_RESULT) return null
        return ApkInstallUiResult(
            succeeded = intent.getBooleanExtra(EXTRA_RESULT_SUCCESS, false),
            message = intent.getStringExtra(EXTRA_RESULT_MESSAGE)
                ?.take(MAX_RESULT_MESSAGE_LENGTH)
                .orEmpty()
                .ifBlank { "Android did not provide an installation result." }
        )
    }

    private const val MAX_RESULT_MESSAGE_LENGTH = 500
}

/** Receives PackageInstaller status updates and forwards final results to Nexora UI. */
class ApkInstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ApkInstallStatusContract.ACTION_INSTALL_STATUS) return

        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE
        )
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmation = intent.pendingConfirmationIntent()
            if (confirmation != null) {
                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirmation) }
                    .onFailure {
                        showResult(
                            context,
                            succeeded = false,
                            message = "Android requested confirmation, but Nexora could not open the system installer. Try the installation again."
                        )
                    }
            } else {
                showResult(
                    context,
                    succeeded = false,
                    message = "Android requested confirmation but did not provide a confirmation screen."
                )
            }
            return
        }

        val succeeded = status == PackageInstaller.STATUS_SUCCESS
        val summary = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                status == PackageInstaller.STATUS_FAILURE_TIMEOUT ->
                "Android timed out while processing the installation."
            status == PackageInstaller.STATUS_SUCCESS ->
                "Android installed the package successfully."
            status == PackageInstaller.STATUS_FAILURE_ABORTED ->
                "Installation was cancelled."
            status == PackageInstaller.STATUS_FAILURE_BLOCKED ->
                "Android blocked this installation because of a device or package policy."
            status == PackageInstaller.STATUS_FAILURE_CONFLICT ->
                "The package conflicts with an existing installation or signing certificate."
            status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                "This package is incompatible with the device or Android version."
            status == PackageInstaller.STATUS_FAILURE_INVALID ->
                "Android rejected the APK set as invalid."
            status == PackageInstaller.STATUS_FAILURE_STORAGE ->
                "There is not enough storage to complete the installation."
            else -> "Android could not complete the installation."
        }
        val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.take(240)
        showResult(
            context,
            succeeded,
            if (detail == null) summary else "$summary\n$detail"
        )
    }

    private fun showResult(context: Context, succeeded: Boolean, message: String) {
        val resultIntent = Intent(context, com.snowgemm.nexora.MainActivity::class.java)
            .setAction(ApkInstallStatusContract.ACTION_INSTALL_RESULT)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(ApkInstallStatusContract.EXTRA_RESULT_SUCCESS, succeeded)
            .putExtra(ApkInstallStatusContract.EXTRA_RESULT_MESSAGE, message)
        runCatching { context.startActivity(resultIntent) }
    }

    @Suppress("DEPRECATION")
    private fun Intent.pendingConfirmationIntent(): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
        }
}
