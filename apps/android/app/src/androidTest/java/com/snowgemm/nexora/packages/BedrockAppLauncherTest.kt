package com.snowgemm.nexora.packages

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BedrockAppLauncherTest {
    @Test
    fun resolvesAnExportedEnabledLauncherIntoItsOwnAndroidTask() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val launchIntent = BedrockAppLauncher.resolveLaunchIntent(
            context.packageManager,
            context.packageName
        )

        assertNotNull("The test app must expose its own launcher activity.", launchIntent)
        assertEquals(context.packageName, launchIntent?.component?.packageName)
        assertTrue(
            "Launcher intents must use a separate Android task.",
            launchIntent!!.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0
        )
    }

    @Test
    fun neverReturnsAMinecraftIntentWhenAndroidCannotResolveOne() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val packageManager = context.packageManager
        val rawIntent = packageManager.getLaunchIntentForPackage(
            BedrockInstallationDetector.PACKAGE_NAME
        )

        if (rawIntent == null) {
            assertNull(BedrockAppLauncher.resolveLaunchIntent(packageManager))
        } else {
            val validatedIntent = BedrockAppLauncher.resolveLaunchIntent(packageManager)
            if (validatedIntent != null) {
                assertEquals(
                    BedrockInstallationDetector.PACKAGE_NAME,
                    validatedIntent.component?.packageName
                )
                assertTrue(
                    validatedIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0
                )
            }
        }
    }
}
