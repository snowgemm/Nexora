package com.snowgemm.nexora.packages

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Resolves only an exported, enabled launcher activity belonging to the installed
 * Minecraft Bedrock package. The game remains in its own Android task and process.
 */
internal object BedrockAppLauncher {
    fun resolveLaunchIntent(packageManager: PackageManager): Intent? {
        val intent = packageManager.getLaunchIntentForPackage(
            BedrockInstallationDetector.PACKAGE_NAME
        ) ?: return null

        val activityInfo = resolveActivityInfo(packageManager, intent) ?: return null
        val decision = BedrockLaunchPolicy.evaluate(
            expectedPackageName = BedrockInstallationDetector.PACKAGE_NAME,
            candidate = BedrockLaunchCandidate(
                packageName = activityInfo.packageName,
                className = activityInfo.name,
                exported = activityInfo.exported,
                enabled = activityInfo.enabled && activityInfo.applicationInfo.enabled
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
            PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
        )?.activityInfo
    } else {
        packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
    }
}
