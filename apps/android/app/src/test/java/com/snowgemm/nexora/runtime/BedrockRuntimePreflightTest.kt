package com.snowgemm.nexora.runtime

import com.snowgemm.nexora.packages.BedrockSourceArtifactReference
import com.snowgemm.nexora.packages.BedrockSourceInspection
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BedrockRuntimePreflightTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun findsArm64CoreInSplitApkWithoutCopyingGameFiles() {
        val baseApk = createApk("base.apk")
        val splitApk = createApk("split-config-arm64.apk", arm64ElfHeader())
        val inspection = createInspection(
            version = "1.21.80.0",
            apks = listOf(baseApk, splitApk)
        )
        val before = temporaryFolder.root.walkTopDown()
            .filter(File::isFile)
            .map { it.relativeTo(temporaryFolder.root).path }
            .toSet()

        val result = BedrockRuntimePreflight.evaluate(
            inspection,
            BedrockRuntimeDeviceProfile(28, listOf("arm64-v8a"))
        )

        val after = temporaryFolder.root.walkTopDown()
            .filter(File::isFile)
            .map { it.relativeTo(temporaryFolder.root).path }
            .toSet()
        assertTrue(result.candidateForHostedRuntimeCompatibilityTest)
        assertEquals(
            "split-config-arm64.apk!/lib/arm64-v8a/libminecraftpe.so",
            result.coreLibraryLocation
        )
        assertEquals(before, after)
        assertTrue(result.formatSummary().contains("Not launch-ready"))
        assertTrue(result.formatSummary().contains("does not verify package identity"))
    }

    @Test
    fun acceptsNewTwoPartMinecraftVersionLabels() {
        val apk = createApk("base.apk", arm64ElfHeader())
        val result = evaluate(createInspection("26.10", listOf(apk)))

        assertTrue(result.candidateForHostedRuntimeCompatibilityTest)
    }

    @Test
    fun blocksAndroidBelowApi28() {
        val apk = createApk("base.apk", arm64ElfHeader())
        val result = evaluate(createInspection("1.21.80", listOf(apk)), sdkInt = 27)

        assertFalse(result.candidateForHostedRuntimeCompatibilityTest)
        assertTrue(result.blockers.any { it.code == "ANDROID_API_TOO_OLD" })
    }

    @Test
    fun blocksDevicesWithoutArm64Abi() {
        val apk = createApk("base.apk", arm64ElfHeader())
        val result = evaluate(
            createInspection("1.21.80", listOf(apk)),
            abis = listOf("x86_64")
        )

        assertFalse(result.candidateForHostedRuntimeCompatibilityTest)
        assertTrue(result.blockers.any { it.code == "ARM64_ABI_UNAVAILABLE" })
    }

    @Test
    fun blocksMinecraftOlderThanUpstreamBaseline() {
        val apk = createApk("base.apk", arm64ElfHeader())
        val result = evaluate(createInspection("1.21.79.0", listOf(apk)))

        assertFalse(result.candidateForHostedRuntimeCompatibilityTest)
        assertTrue(result.blockers.any { it.code == "MINECRAFT_VERSION_TOO_OLD" })
    }

    @Test
    fun blocksUnknownMinecraftVersion() {
        val apk = createApk("base.apk", arm64ElfHeader())
        val result = evaluate(createInspection("preview-build", listOf(apk)))

        assertFalse(result.candidateForHostedRuntimeCompatibilityTest)
        assertTrue(result.blockers.any { it.code == "MINECRAFT_VERSION_UNKNOWN" })
    }

    @Test
    fun blocksMissingCoreLibrary() {
        val apk = createApk("base.apk")
        val result = evaluate(createInspection("1.21.80", listOf(apk)))

        assertFalse(result.candidateForHostedRuntimeCompatibilityTest)
        assertTrue(result.blockers.any { it.code == "CORE_LIBRARY_MISSING" })
    }

    @Test
    fun blocksNonArm64ElfEvenWhenItUsesArm64ApkEntryPath() {
        val apk = createApk("base.apk", elfHeader(machine = 40))
        val result = evaluate(createInspection("1.21.80", listOf(apk)))

        assertFalse(result.candidateForHostedRuntimeCompatibilityTest)
        assertTrue(result.blockers.any { it.code == "CORE_LIBRARY_NOT_ARM64_ELF" })
    }

    @Test
    fun installerMetadataDoesNotChangeCompatibilityOrProveEntitlement() {
        val apk = createApk("base.apk", arm64ElfHeader())
        val baseInspection = createInspection("1.21.80", listOf(apk))
        val unknownInstaller = evaluate(baseInspection.copy(installingPackageName = null))
        val playInstaller = evaluate(baseInspection.copy(installingPackageName = "com.android.vending"))

        assertEquals(
            unknownInstaller.candidateForHostedRuntimeCompatibilityTest,
            playInstaller.candidateForHostedRuntimeCompatibilityTest
        )
        assertTrue(playInstaller.formatSummary().contains("does not verify package identity"))
        assertTrue(playInstaller.formatSummary().contains("Not launch-ready"))
    }

    @Test
    fun findsCoreLibraryInAndroidNativeLibraryDirectory() {
        val apk = createApk("base.apk")
        val nativeDirectory = temporaryFolder.newFolder("native-libs")
        File(nativeDirectory, BedrockRuntimePreflight.CORE_LIBRARY)
            .writeBytes(arm64ElfHeader())
        val inspection = createInspection("1.21.80", listOf(apk), nativeDirectory)

        val result = evaluate(inspection)

        assertTrue(result.candidateForHostedRuntimeCompatibilityTest)
        assertEquals(
            File(nativeDirectory, BedrockRuntimePreflight.CORE_LIBRARY).absolutePath,
            result.coreLibraryLocation
        )
    }

    private fun evaluate(
        inspection: BedrockSourceInspection,
        sdkInt: Int = 35,
        abis: List<String> = listOf("arm64-v8a")
    ): BedrockRuntimePreflightResult = BedrockRuntimePreflight.evaluate(
        inspection,
        BedrockRuntimeDeviceProfile(sdkInt, abis)
    )

    private fun createInspection(
        version: String?,
        apks: List<File>,
        nativeLibraryDirectory: File? = temporaryFolder.newFolder("native-" + System.nanoTime())
    ): BedrockSourceInspection = BedrockSourceInspection(
        packageName = "com.mojang.minecraftpe",
        versionName = version,
        versionCode = 1L,
        lastUpdateTime = 1L,
        currentSignerSha256 = setOf("A".repeat(64)),
        artifacts = apks.mapIndexed { index, file ->
            BedrockSourceArtifactReference(
                splitName = if (index == 0) null else "config.arm64_v8a_" + index,
                sourceFile = file,
                sizeBytes = file.length()
            )
        },
        nativeLibraryDirectoryAvailable = nativeLibraryDirectory?.isDirectory == true,
        totalApkBytes = apks.sumOf(File::length),
        installingPackageName = null,
        nativeLibraryDirectory = nativeLibraryDirectory
    )

    private fun createApk(name: String, coreLibraryHeader: ByteArray? = null): File {
        val file = File(temporaryFolder.root, name)
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            zip.putNextEntry(ZipEntry("assets/preflight-marker.txt"))
            zip.write(byteArrayOf(1, 2, 3))
            zip.closeEntry()
            if (coreLibraryHeader != null) {
                zip.putNextEntry(ZipEntry("lib/arm64-v8a/libminecraftpe.so"))
                zip.write(coreLibraryHeader)
                zip.closeEntry()
            }
        }
        return file
    }

    private fun arm64ElfHeader(): ByteArray = elfHeader(machine = 183, elfClass = 2)

    private fun elfHeader(machine: Int, elfClass: Int = 2): ByteArray =
        ByteArray(20).apply {
            this[0] = 0x7f.toByte()
            this[1] = 'E'.code.toByte()
            this[2] = 'L'.code.toByte()
            this[3] = 'F'.code.toByte()
            this[4] = elfClass.toByte()
            this[5] = 1
            this[6] = 1
            this[18] = (machine and 0xFF).toByte()
            this[19] = ((machine ushr 8) and 0xFF).toByte()
        }
}
