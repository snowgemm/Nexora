package com.snowgemm.nexora.packages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class BedrockLaunchPolicyTest {
    private val expectedPackage = BedrockInstallationDetector.PACKAGE_NAME

    @Test
    fun acceptsAnExportedEnabledActivityFromMinecraftPackage() {
        val result = BedrockLaunchPolicy.evaluate(
            expectedPackage,
            BedrockLaunchCandidate(
                packageName = expectedPackage,
                className = "com.mojang.minecraftpe.MainActivity",
                exported = true,
                enabled = true
            )
        )
        assertEquals(
            BedrockLaunchDecision.Launchable("com.mojang.minecraftpe.MainActivity"),
            result
        )
    }

    @Test
    fun rejectsMissingOrUnnamedActivity() {
        assertSame(
            BedrockLaunchDecision.NoActivity,
            BedrockLaunchPolicy.evaluate(expectedPackage, null)
        )
        assertSame(
            BedrockLaunchDecision.NoActivity,
            BedrockLaunchPolicy.evaluate(
                expectedPackage,
                BedrockLaunchCandidate(expectedPackage, "", true, true)
            )
        )
    }

    @Test
    fun rejectsActivityFromAnotherPackage() {
        assertSame(
            BedrockLaunchDecision.WrongPackage,
            BedrockLaunchPolicy.evaluate(
                expectedPackage,
                BedrockLaunchCandidate("com.example.other", "MainActivity", true, true)
            )
        )
    }

    @Test
    fun rejectsNonExportedActivity() {
        assertSame(
            BedrockLaunchDecision.NotExported,
            BedrockLaunchPolicy.evaluate(
                expectedPackage,
                BedrockLaunchCandidate(expectedPackage, "MainActivity", false, true)
            )
        )
    }

    @Test
    fun rejectsDisabledActivityOrApplication() {
        assertSame(
            BedrockLaunchDecision.Disabled,
            BedrockLaunchPolicy.evaluate(
                expectedPackage,
                BedrockLaunchCandidate(expectedPackage, "MainActivity", true, false)
            )
        )
    }
}
