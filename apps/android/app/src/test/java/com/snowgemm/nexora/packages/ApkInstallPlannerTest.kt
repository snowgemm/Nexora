package com.snowgemm.nexora.packages

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkInstallPlannerTest {
    @Test
    fun putsBaseFirstAndUsesGeneratedSessionNames() {
        val report = report(
            artifact("config.apk", "config.arm64_v8a", 300L),
            artifact("feature.apk", "feature_worlds", 200L),
            artifact("base.apk", null, 1_000L)
        )

        val plan = ApkInstallPlanner.create(report, setOf("AA11"))

        assertEquals(BedrockInstallationDetector.PACKAGE_NAME, plan.packageName)
        assertEquals(1_500L, plan.totalSizeBytes)
        assertEquals(listOf(2, 0, 1), plan.entries.map { it.sourceIndex })
        assertEquals("base.apk", plan.entries.first().sessionName)
        assertEquals(3, plan.entries.map { it.sessionName }.distinct().size)
        assertEquals(report.artifacts[2].fileSha256, plan.entries.first().sha256)
        assertTrue(plan.entries.drop(1).all { it.sessionName.startsWith("split-") })
    }

    @Test
    fun rejectsAnInconsistentSet() {
        val invalid = report(artifact("feature.apk", "feature", 100L), consistent = false)
        assertThrows(IllegalArgumentException::class.java) {
            ApkInstallPlanner.create(invalid, setOf("AA11"))
        }
    }

    @Test
    fun rejectsPackagesOutsideTheSupportedMinecraftTarget() {
        val unsupported = report(
            artifact("base.apk", null, 100L, packageName = "com.example.other"),
            packageName = "com.example.other"
        )
        assertThrows(IllegalArgumentException::class.java) {
            ApkInstallPlanner.create(unsupported, setOf("AA11"))
        }
    }

    @Test
    fun rejectsApkSetsSignedByADifferentCertificate() {
        val report = report(artifact("base.apk", null, 100L))
        assertThrows(IllegalArgumentException::class.java) {
            ApkInstallPlanner.create(report, setOf("BB22"))
        }
    }

    @Test
    fun rejectsMalformedPreflightDigest() {
        val malformed = report(
            artifact("base.apk", null, 100L).copy(fileSha256 = "not-a-sha256")
        )
        assertThrows(IllegalArgumentException::class.java) {
            ApkInstallPlanner.create(malformed, setOf("AA11"))
        }
    }

    @Test
    fun rejectsMissingBaseAndEmptyFiles() {
        val missingBase = report(artifact("feature.apk", "feature", 100L))
        assertThrows(IllegalArgumentException::class.java) {
            ApkInstallPlanner.create(missingBase, setOf("AA11"))
        }

        val emptyBase = report(artifact("base.apk", null, 0L))
        assertThrows(IllegalArgumentException::class.java) {
            ApkInstallPlanner.create(emptyBase, setOf("AA11"))
        }
    }

    private fun report(
        vararg artifacts: ApkSplitArtifact,
        consistent: Boolean = true,
        packageName: String = BedrockInstallationDetector.PACKAGE_NAME
    ) = ApkSplitSetReport(
        packageName = packageName,
        versionCode = 1L,
        artifacts = artifacts.toList(),
        roles = emptyMap(),
        errors = if (consistent) emptyList() else listOf("invalid test set"),
        warnings = emptyList(),
        deviceCompatibleAbis = setOf("arm64-v8a")
    )

    private fun artifact(
        name: String,
        splitName: String?,
        sizeBytes: Long,
        packageName: String = BedrockInstallationDetector.PACKAGE_NAME
    ) = ApkSplitArtifact(
        displayName = name,
        packageName = packageName,
        versionCode = 1L,
        splitName = splitName,
        configForSplit = null,
        isFeatureSplit = if (splitName == null) null else true,
        currentSignerSha256 = setOf("AA11"),
        fileSha256 = MessageDigest.getInstance("SHA-256")
            .digest(name.toByteArray())
            .joinToString("") { "%02X".format(it.toInt() and 0xFF) },
        fileSizeBytes = sizeBytes,
        nativeAbis = emptySet(),
        signatureVerification = ApkSignatureVerification.UNAVAILABLE_ON_THIS_ANDROID_VERSION
    )
}
