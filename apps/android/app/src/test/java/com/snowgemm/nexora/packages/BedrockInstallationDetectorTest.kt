package com.snowgemm.nexora.packages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BedrockInstallationDetectorTest {
    @Test
    fun queriesOnlyTheKnownBedrockPackageAndReturnsVersionMetadata() {
        var requestedPackage: String? = null
        val expected = BedrockPackageMetadata(
            packageName = BedrockInstallationDetector.PACKAGE_NAME,
            versionName = "test-version",
            versionCode = 123L
        )

        val result = BedrockInstallationDetector { packageName ->
            requestedPackage = packageName
            expected
        }.detect()

        assertEquals(BedrockInstallationDetector.PACKAGE_NAME, requestedPackage)
        assertTrue(result is BedrockInstallationStatus.Installed)
        assertEquals(expected, (result as BedrockInstallationStatus.Installed).metadata)
    }

    @Test
    fun reportsNotDetectedWhenPackageManagerCannotFindThePackage() {
        val result = BedrockInstallationDetector { null }.detect()

        assertEquals(BedrockInstallationStatus.NotDetected, result)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMetadataForAnUnexpectedPackage() {
        BedrockInstallationDetector {
            BedrockPackageMetadata(
                packageName = "com.example.unrelated",
                versionName = null,
                versionCode = 1L
            )
        }.detect()
    }
}
