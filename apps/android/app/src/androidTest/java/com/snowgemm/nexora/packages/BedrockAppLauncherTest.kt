package com.snowgemm.nexora.packages

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BedrockAppLauncherTest {
    @Test
    fun resolvesOnlyAnInstalledMinecraftLauncherActivity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val packageManager = context.packageManager
        val installed = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(
                    BedrockInstallationDetector.PACKAGE_NAME,
                    PackageManager.ApplicationInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(BedrockInstallationDetector.PACKAGE_NAME, 0)
            }
        }.isSuccess

        val launchIntent = BedrockAppLauncher.resolveLaunchIntent(packageManager)
        if (!installed) {
            assertNull(
                "An absent Minecraft package must not produce a launch intent.",
                launchIntent
            )
        } else {
            assertNotNull(
                "An installed Minecraft package must expose a launcher activity.",
                launchIntent
            )
            assertEquals(
                BedrockInstallationDetector.PACKAGE_NAME,
                launchIntent?.component?.packageName
            )
            org.junit.Assert.assertTrue(
                "Minecraft must launch in its own Android task.",
                launchIntent!!.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0
            )
        }
    }
}
