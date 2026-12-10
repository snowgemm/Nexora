package com.snowgemm.nexora.packages

import android.content.Intent
import android.content.pm.PackageManager

/**
 * Resolves the Android launcher activity for an already-installed Minecraft Bedrock package.
 * This intentionally starts the official app as a separate Android task; it does not load
 * Minecraft code or private data into Nexora's process.
 */
internal object BedrockAppLauncher {
    fun resolveLaunchIntent(packageManager: PackageManager): Intent? =
        packageManager.getLaunchIntentForPackage(BedrockInstallationDetector.PACKAGE_NAME)
}
