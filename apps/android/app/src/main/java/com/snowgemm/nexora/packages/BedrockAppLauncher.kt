package com.snowgemm.nexora.packages

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Resolves only an exported, enabled launcher activity belonging to the installed
 * Minecraft Bedrock package. The game remains in its own Android task and process.
 */
internal object BedrockAppLauncher {
    fun resolveLaunchIntent(packageManager: PackageManager): Intent? =
        resolveLaunchIntent(packageManager, BedrockInstallationDetector.PACKAGE_NAME)

    internal fun resolveLaunchIntent(
        packageManager: PackageManager,
        targetPackageName: String
    ): Intent? {
        val intent = packageManager.getLaunchIntentForPackage(targetPackageName) ?: return null

        val activityInfo = resolveActivityInfo(packageManager, intent) ?: return null
        val decision = BedrockLaunchPolicy.evaluate(
            expectedPackageName = targetPackageName,
            candidate = BedrockLaunchCandidate(
                packageName = activityInfo.packageName,
                className = activityInfo.name,
                exported = activityInfo.exported,
                enabled = activityInfo.enabled && activityInfo.applicationInfo?.enabled == true
            )
        )
        if (decision !is BedrockLaunchDecision.Launchable) return null

        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Suppress("DEPRECATION")
    private fun resolveActivityInfo(
        packageManager: PackageManager,
        intent: Intent
    ) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.resolveActivity(
            intent,
            PackageManager.ResolveInfoFlags.of(0L)
        )?.activityInfo
    } else {
        packageManager.resolveActivity(intent, 0)?.activityInfo
    }
}
