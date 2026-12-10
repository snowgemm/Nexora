package com.snowgemm.nexora.packages

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BedrockInstalledSourceInspectorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun inspectsOriginalInstalledApksWithoutCreatingACopy() {
        val installedDirectory = temporaryFolder.newFolder("installed-package")
        val nexoraDirectory = temporaryFolder.newFolder("nexora-files")
        val source = createSource(installedDirectory)
        val before = nexoraDirectory.listFiles().orEmpty().map { it.name }.toSet()

        val inspected = BedrockInstalledSourceInspector(
            InstalledBedrockSourceProvider { source }
        ).inspect()

        val after = nexoraDirectory.listFiles().orEmpty().map { it.name }.toSet()
        assertEquals(before, after)
        assertEquals(BedrockInstallationDetector.PACKAGE_NAME, inspected.packageName)
        assertEquals(2, inspected.artifacts.size)
        assertEquals(source.artifacts.first().sourceFile.canonicalFile, inspected.artifacts[0].sourceFile)
        assertEquals(source.artifacts.last().sourceFile.canonicalFile, inspected.artifacts[1].sourceFile)
        assertEquals(source.artifacts.sumOf { it.sourceFile.length() }, inspected.totalApkBytes)
        assertTrue(inspected.nativeLibraryDirectoryAvailable)
        assertTrue(inspected.googlePlayInstallerRecorded)
        assertTrue(inspected.formatSummary().contains("Google Play installer metadata: detected"))
        assertTrue(inspected.formatSummary().contains("does not verify purchase or game entitlement"))
        assertTrue(inspected.formatSummary().contains("no copy or download"))
        assertTrue(inspected.formatSummary().contains("0 bytes"))
    }

    @Test
    fun doesNotTreatNonPlayInstallerMetadataAsGooglePlayOrEntitlement() {
        val source = createSource().copy(installingPackageName = "com.example.installer")
        val inspected = BedrockInstalledSourceInspector(
            InstalledBedrockSourceProvider { source }
        ).inspect()

        assertFalse(inspected.googlePlayInstallerRecorded)
        assertTrue(inspected.formatSummary().contains("Google Play installer metadata: not confirmed"))
        assertTrue(inspected.formatSummary().contains("does not verify purchase or game entitlement"))
    }

    @Test
    fun exposesInstalledSignerFingerprintsAsUnverifiedDiagnosticMetadata() {
        val firstFingerprint = "A".repeat(64)
        val secondFingerprint = "B".repeat(64)
        val source = createSource().copy(
            currentSignerSha256 = setOf(secondFingerprint, firstFingerprint)
        )
        val summary = BedrockInstalledSourceInspector(
            InstalledBedrockSourceProvider { source }
        ).inspect().formatSummary()

        assertTrue(summary.contains("Installed package signer SHA-256 (Android-reported):"))
        assertTrue(summary.contains("  " + firstFingerprint))
        assertTrue(summary.contains("  " + secondFingerprint))
        assertTrue(summary.contains("not independently matched to a trusted Mojang publisher certificate"))
        assertTrue(summary.indexOf(firstFingerprint) < summary.indexOf(secondFingerprint))
    }

    @Test
    fun rejectsUnexpectedPackage() {
        val source = createSource().copy(packageName = "com.example.fake")
        assertInspectionFails(source)
    }

    @Test
    fun rejectsMissingBaseApk() {
        val source = createSource()
        assertInspectionFails(source.copy(artifacts = listOf(source.artifacts.last())))
    }

    @Test
    fun rejectsDuplicateSplitNames() {
        val source = createSource()
        val duplicate = File(temporaryFolder.root, "extra-split.apk").apply { writeText("extra") }
        assertInspectionFails(
            source.copy(
                artifacts = source.artifacts + source.artifacts.last().copy(sourceFile = duplicate)
            )
        )
    }

    @Test
    fun rejectsMissingSignerMetadata() {
        assertInspectionFails(createSource().copy(currentSignerSha256 = emptySet()))
    }

    @Test
    fun rejectsMissingApkFiles() {
        val source = createSource()
        source.artifacts.first().sourceFile.delete()
        assertInspectionFails(source)
    }

    @Test
    fun reportsMissingNativeLibraryDirectoryWithoutRejectingPackageInspection() {
        val source = createSource().copy(nativeLibraryDirectory = null)
        val inspected = BedrockInstalledSourceInspector(
            InstalledBedrockSourceProvider { source }
        ).inspect()

        assertFalse(inspected.nativeLibraryDirectoryAvailable)
    }

    private fun assertInspectionFails(source: InstalledBedrockSource) {
        val failure = runCatching {
            BedrockInstalledSourceInspector(InstalledBedrockSourceProvider { source }).inspect()
        }.exceptionOrNull()
        assertTrue("Expected invalid source to be rejected.", failure is java.io.IOException)
    }

    private fun createSource(
        installedDirectory: File = temporaryFolder.newFolder("installed-${System.nanoTime()}")
    ): InstalledBedrockSource {
        val base = File(installedDirectory, "base.apk").apply { writeText("base-apk-content") }
        val split = File(installedDirectory, "split-config-arm64.apk").apply { writeText("split-apk-content") }
        val nativeLibraries = File(installedDirectory, "lib").apply { mkdirs() }
        return InstalledBedrockSource(
            packageName = BedrockInstallationDetector.PACKAGE_NAME,
            versionName = "1.21.test",
            versionCode = 123L,
            lastUpdateTime = 456L,
            currentSignerSha256 = setOf("a".repeat(64)),
            artifacts = listOf(
                BedrockSourceInputArtifact(splitName = null, sourceFile = base),
                BedrockSourceInputArtifact(splitName = "config.arm64_v8a", sourceFile = split)
            ),
            nativeLibraryDirectory = nativeLibraries,
            installingPackageName = "com.android.vending"
        )
    }
}
