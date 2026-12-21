package com.snowgemm.nexora.runtime

import com.snowgemm.nexora.packages.BedrockSourceArtifactReference
import com.snowgemm.nexora.packages.BedrockSourceInspection
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
            .writeBytes(createArm64SharedObject())
        val inspection = createInspection("1.21.80", listOf(apk), nativeDirectory)

        val result = evaluate(inspection)

        assertTrue(result.candidateForHostedRuntimeCompatibilityTest)
        assertEquals(
            File(nativeDirectory, BedrockRuntimePreflight.CORE_LIBRARY).absolutePath,
            result.coreLibraryLocation
        )
        assertEquals("libminecraftpe.so", result.nativeLibraryMetadata?.soname)
        assertEquals(
            listOf("liblog.so", "libandroid.so"),
            result.nativeLibraryMetadata?.neededLibraries
        )
        assertTrue(result.nativeLibraryMetadata?.is16KbLoadSegmentAligned == true)
        assertEquals(1, result.nativeLibraryMetadata?.relroSegmentCount)
        assertTrue(result.nativeLibraryMetadata?.is16KbRelroCompliant == true)
    }

    @Test
    fun reportsNon16KbLoadSegmentAlignmentWithoutClaimingRuntimeReadiness() {
        val apk = createApk("base.apk")
        val nativeDirectory = temporaryFolder.newFolder("native-4k")
        File(nativeDirectory, BedrockRuntimePreflight.CORE_LIBRARY)
            .writeBytes(createArm64SharedObject(loadAlignment = 0x1000L))

        val result = evaluate(createInspection("1.21.80", listOf(apk), nativeDirectory))

        assertTrue(result.candidateForHostedRuntimeCompatibilityTest)
        assertFalse(result.nativeLibraryMetadata?.is16KbLoadSegmentAligned == true)
        assertTrue(result.formatSummary().contains("not aligned"))
        assertTrue(result.formatSummary().contains("Not launch-ready"))
    }

    @Test
    fun blocksMalformedElfProgramHeaderMetadataInNativeLibraryDirectory() {
        val apk = createApk("base.apk")
        val nativeDirectory = temporaryFolder.newFolder("native-malformed")
        File(nativeDirectory, BedrockRuntimePreflight.CORE_LIBRARY)
            .writeBytes(createArm64SharedObject(programHeaderOffset = 0x7fffL))

        val result = evaluate(createInspection("1.21.80", listOf(apk), nativeDirectory))

        assertFalse(result.candidateForHostedRuntimeCompatibilityTest)
        assertTrue(result.blockers.any { it.code == "CORE_LIBRARY_ELF_METADATA_INVALID" })
    }

    @Test
    fun acceptsElfWithoutGnuRelroSegment() {
        val apk = createApk("base.apk")
        val nativeDirectory = temporaryFolder.newFolder("native-no-relro")
        File(nativeDirectory, BedrockRuntimePreflight.CORE_LIBRARY).writeBytes(
            createArm64SharedObject(includeRelro = false)
        )

        val metadata = requireNotNull(
            evaluate(createInspection("1.21.80", listOf(apk), nativeDirectory)).nativeLibraryMetadata
        )

        assertEquals(0, metadata.relroSegmentCount)
        assertTrue(metadata.is16KbRelroCompliant)
    }

    @Test
    fun reportsUnalignedRelroWhenWritableDataFollowsInSameLoadSegment() {
        val apk = createApk("base.apk")
        val nativeDirectory = temporaryFolder.newFolder("native-relro-unaligned")
        File(nativeDirectory, BedrockRuntimePreflight.CORE_LIBRARY).writeBytes(
            createArm64SharedObject(
                relroVirtualAddress = 0x10300L,
                relroMemorySize = 0x100L,
                writableLoadMemorySize = 0x5000L
            )
        )

        val result = evaluate(createInspection("1.21.80", listOf(apk), nativeDirectory))
        val metadata = requireNotNull(result.nativeLibraryMetadata)

        assertTrue(result.candidateForHostedRuntimeCompatibilityTest)
        assertFalse(metadata.is16KbRelroCompliant)
        assertTrue(result.formatSummary().contains("16 KiB GNU_RELRO rule: not compliant"))
    }

    @Test
    fun acceptsRelroEndAlignedAt16KbWhenWritableDataFollows() {
        val apk = createApk("base.apk")
        val nativeDirectory = temporaryFolder.newFolder("native-relro-aligned")
        File(nativeDirectory, BedrockRuntimePreflight.CORE_LIBRARY).writeBytes(
            createArm64SharedObject(
                relroVirtualAddress = 0x10000L,
                relroMemorySize = 0x4000L,
                writableLoadMemorySize = 0x5000L
            )
        )

        val metadata = requireNotNull(
            evaluate(createInspection("1.21.80", listOf(apk), nativeDirectory)).nativeLibraryMetadata
        )

        assertEquals(1, metadata.relroSegmentCount)
        assertTrue(metadata.is16KbRelroCompliant)
    }

    @Test
    fun acceptsAlignedRelroEvenWhenItsLoadSegmentIsNotWritable() {
        val apk = createApk("base.apk")
        val nativeDirectory = temporaryFolder.newFolder("native-relro-aligned-read-only-load")
        File(nativeDirectory, BedrockRuntimePreflight.CORE_LIBRARY).writeBytes(
            createArm64SharedObject(
                relroVirtualAddress = 0x10000L,
                relroMemorySize = 0x4000L,
                writableLoadMemorySize = 0x5000L,
                loadSegmentFlags = 4
            )
        )

        val metadata = requireNotNull(
            evaluate(createInspection("1.21.80", listOf(apk), nativeDirectory)).nativeLibraryMetadata
        )

        assertTrue(metadata.is16KbRelroCompliant)
    }

    @Test
    fun reportsUnalignedRelroWithoutWritableLoadAsNonCompliantMetadata() {
        val apk = createApk("base.apk")
        val nativeDirectory = temporaryFolder.newFolder("native-relro-unaligned-read-only-load")
        File(nativeDirectory, BedrockRuntimePreflight.CORE_LIBRARY).writeBytes(
            createArm64SharedObject(
                relroVirtualAddress = 0x10300L,
                relroMemorySize = 0x100L,
                writableLoadMemorySize = 0x5000L,
                loadSegmentFlags = 4
            )
        )

        val result = evaluate(createInspection("1.21.80", listOf(apk), nativeDirectory))
        val metadata = requireNotNull(result.nativeLibraryMetadata)

        assertFalse(metadata.is16KbRelroCompliant)
        assertEquals(null, result.nativeLibraryAuditFailure)
        assertEquals(0, result.nativeLibraryInventory.failedLibraryCount)
    }

    @Test
    fun acceptsUnalignedRelroThatEndsAtWritableLoadBoundary() {
        val apk = createApk("base.apk")
        val nativeDirectory = temporaryFolder.newFolder("native-relro-load-boundary")
        File(nativeDirectory, BedrockRuntimePreflight.CORE_LIBRARY).writeBytes(
            createArm64SharedObject(
                relroVirtualAddress = 0x10300L,
                relroMemorySize = 0x100L,
                loadFileSize = 0x400L,
                writableLoadMemorySize = 0x400L
            )
        )

        val metadata = requireNotNull(
            evaluate(createInspection("1.21.80", listOf(apk), nativeDirectory)).nativeLibraryMetadata
        )

        assertTrue(metadata.is16KbRelroCompliant)
    }

    @Test
    fun buildsTransitiveDependencyGraphAndSeparatesUninspectedFromExternalLibraries() {
        val core = dependencyReport(
            soname = "libminecraftpe.so",
            needed = listOf("libhelper.so", "liblog.so")
        )
        val helper = dependencyReport(
            soname = "libhelper.so",
            needed = listOf("libtransport.so", "libcompressed.so")
        )
        val transport = dependencyReport(
            soname = "libtransport.so",
            needed = listOf("libm.so")
        )
        val inventory = dependencyInventory(
            apkLibraries = listOf(
                apkLibraryEntry("libhelper-impl.so", helper),
                apkLibraryEntry("libtransport.so", transport),
                apkLibraryEntry("libcompressed.so", metadata = null)
            )
        )

        val graph = requireNotNull(inventory.dependencyGraph("libminecraftpe.so", core))

        assertEquals(
            listOf("libhelper-impl.so", "libminecraftpe.so", "libtransport.so"),
            graph.inspectedLibraryNames
        )
        assertEquals(
            listOf("libhelper-impl.so", "libtransport.so"),
            graph.packagedDependencyNamesWithMetadata
        )
        assertEquals(
            listOf("libcompressed.so"),
            graph.packagedDependencyNamesWithoutMetadata
        )
        assertEquals(listOf("liblog.so", "libm.so"), graph.externalDependencyNames)
        assertTrue(graph.ambiguousDependencyNames.isEmpty())
        assertEquals(0, graph.dependencyCycleCount)
        assertTrue(graph.inventoryIncomplete)

        val summary = inventory.formatSummary(core)
        assertTrue(summary.contains("Static DT_NEEDED graph (not an Android linker test)"))
        assertTrue(summary.contains("Android/vendor/runtime candidates; not resolved here"))
        assertTrue(summary.contains("Static dependency graph is incomplete"))
    }

    @Test
    fun reportsCyclesWithoutRecursingForever() {
        val core = dependencyReport(
            soname = "libminecraftpe.so",
            needed = listOf("libhelper.so")
        )
        val helper = dependencyReport(
            soname = "libhelper.so",
            needed = listOf("libminecraftpe.so", "libhelper.so")
        )
        val inventory = dependencyInventory(
            apkLibraries = listOf(apkLibraryEntry("libhelper.so", helper))
        )

        val graph = requireNotNull(inventory.dependencyGraph("libminecraftpe.so", core))

        assertEquals(
            listOf("libhelper.so", "libminecraftpe.so"),
            graph.inspectedLibraryNames
        )
        assertTrue(graph.dependencyCycleCount > 0)
    }

    @Test
    fun reportsAmbiguousSonameAliasesInsteadOfSelectingAnArbitraryLibrary() {
        val core = dependencyReport(
            soname = "libminecraftpe.so",
            needed = listOf("libshared.so")
        )
        val inventory = dependencyInventory(
            apkLibraries = listOf(
                apkLibraryEntry("libshared-a.so", dependencyReport("libshared.so", emptyList())),
                apkLibraryEntry("libshared-b.so", dependencyReport("libshared.so", emptyList()))
            )
        )

        val graph = requireNotNull(inventory.dependencyGraph("libminecraftpe.so", core))

        assertEquals(listOf("libshared.so"), graph.ambiguousDependencyNames)
        assertTrue(graph.packagedDependencyNamesWithMetadata.isEmpty())
    }

    @Test
    fun boundsStaticDependencyGraphEdgeTraversal() {
        val core = dependencyReport(
            soname = "libminecraftpe.so",
            needed = (0 until 8_200).map { index -> "libexternal$index.so" }
        )
        val graph = requireNotNull(
            dependencyInventory(emptyList()).dependencyGraph("libminecraftpe.so", core)
        )

        assertTrue(graph.traversalTruncated)
        assertTrue(graph.inventoryIncomplete)
        assertEquals(8_192, graph.externalDependencyNames.size)
    }

    private fun dependencyInventory(
        apkLibraries: List<BedrockApkNativeLibraryEntry>
    ): BedrockNativeLibraryInventory = BedrockNativeLibraryInventory(
        apkLibraries = apkLibraries,
        nativeDirectoryLibraries = emptyList(),
        apkScanFailures = emptyList(),
        apkAlignmentScanFailures = emptyList(),
        nativeDirectoryFailure = null,
        wasTruncated = false
    )

    private fun apkLibraryEntry(
        name: String,
        metadata: Elf64NativeLibraryReport?
    ): BedrockApkNativeLibraryEntry = BedrockApkNativeLibraryEntry(
        name = name,
        sourceApk = "fixture.apk",
        sizeBytes = 128L,
        compressionMethod = if (metadata == null) 8 else 0,
        dataOffsetBytes = null,
        is16KbDataAligned = null,
        zipAlignmentFailure = null,
        elfMetadata = metadata,
        elfInspectionFailure = null
    )

    private fun dependencyReport(
        soname: String?,
        needed: List<String>
    ): Elf64NativeLibraryReport = Elf64NativeLibraryReport(
        soname = soname,
        neededLibraries = needed,
        loadSegmentCount = 1,
        minimumLoadSegmentAlignmentBytes = 16_384L,
        is16KbLoadSegmentAligned = true,
        relroSegmentCount = 0,
        is16KbRelroCompliant = true
    )

    private fun createArm64SharedObject(
        loadAlignment: Long = 0x4000L,
        programHeaderOffset: Long = 64L,
        includeRelro: Boolean = true,
        relroVirtualAddress: Long? = null,
        relroMemorySize: Long = 0x100L,
        loadFileSize: Long? = null,
        writableLoadMemorySize: Long? = null,
        loadSegmentFlags: Int = 6
    ): ByteArray {
        val names = listOf("liblog.so", "libandroid.so", "libminecraftpe.so")
        val stringTable = ByteArrayOutputStream()
        val offsets = linkedMapOf<String, Long>()
        stringTable.write(0)
        names.forEach { name ->
            offsets[name] = stringTable.size().toLong()
            stringTable.write(name.toByteArray(Charsets.UTF_8))
            stringTable.write(0)
        }
        val strings = stringTable.toByteArray()
        val dynamicEntries = listOf(
            1L to offsets.getValue("liblog.so"),
            1L to offsets.getValue("libandroid.so"),
            5L to 0x10300L,
            10L to strings.size.toLong(),
            14L to offsets.getValue("libminecraftpe.so"),
            0L to 0L
        )
        val bytes = ByteArray(0x400 + strings.size)
        val actualLoadFileSize = loadFileSize ?: bytes.size.toLong()
        require(actualLoadFileSize in 1..bytes.size.toLong())
        val actualRelroAddress = relroVirtualAddress
            ?: (0x10000L + actualLoadFileSize - relroMemorySize)
        val actualRelroOffset = actualRelroAddress - 0x10000L
        require(actualRelroOffset >= 0L && actualRelroOffset <= actualLoadFileSize)
        val actualRelroFileSize = minOf(relroMemorySize, actualLoadFileSize - actualRelroOffset)
        val actualLoadMemorySize = writableLoadMemorySize
            ?: maxOf(actualLoadFileSize, actualRelroAddress + relroMemorySize - 0x10000L)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bytes[0] = 0x7f
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 2
        bytes[5] = 1
        bytes[6] = 1
        buffer.putShort(16, 3.toShort())
        buffer.putShort(18, 183.toShort())
        buffer.putInt(20, 1)
        buffer.putLong(32, programHeaderOffset)
        buffer.putShort(52, 64.toShort())
        buffer.putShort(54, 56.toShort())
        buffer.putShort(56, (if (includeRelro) 3 else 2).toShort())

        buffer.position(64)
        buffer.putInt(1)
        buffer.putInt(loadSegmentFlags)
        buffer.putLong(0L)
        buffer.putLong(0x10000L)
        buffer.putLong(0L)
        buffer.putLong(actualLoadFileSize)
        buffer.putLong(actualLoadMemorySize)
        buffer.putLong(loadAlignment)
        buffer.putInt(2)
        buffer.putInt(6)
        buffer.putLong(0x200L)
        buffer.putLong(0x10200L)
        buffer.putLong(0L)
        buffer.putLong((dynamicEntries.size * 16).toLong())
        buffer.putLong((dynamicEntries.size * 16).toLong())
        buffer.putLong(8L)
        if (includeRelro) {
            buffer.putInt(0x6474e552)
            buffer.putInt(4)
            buffer.putLong(actualRelroOffset)
            buffer.putLong(actualRelroAddress)
            buffer.putLong(0L)
            buffer.putLong(actualRelroFileSize)
            buffer.putLong(relroMemorySize)
            buffer.putLong(1L)
        }

        buffer.position(0x200)
        dynamicEntries.forEach { (tag, value) ->
            buffer.putLong(tag)
            buffer.putLong(value)
        }
        System.arraycopy(strings, 0, bytes, 0x300, strings.size)
        return bytes
    }

    @Test
    fun reportsKernelPageSizeWithoutTreatingFourKilobytesAsACompatibilityBlocker() {
        val apk = createApk("base.apk", arm64ElfHeader())
        val result = BedrockRuntimePreflight.evaluate(
            createInspection("1.21.80", listOf(apk)),
            BedrockRuntimeDeviceProfile(35, listOf("arm64-v8a"), pageSizeBytes = 4096L)
        )

        assertTrue(result.candidateForHostedRuntimeCompatibilityTest)
        assertEquals(4096L, result.devicePageSizeBytes)
        assertTrue(result.formatSummary().contains("Kernel page size: 4 KiB (4096 bytes)"))
    }

    @Test
    fun reportsSixteenKilobyteKernelPageSize() {
        val apk = createApk("base.apk", arm64ElfHeader())
        val result = BedrockRuntimePreflight.evaluate(
            createInspection("1.21.80", listOf(apk)),
            BedrockRuntimeDeviceProfile(35, listOf("arm64-v8a"), pageSizeBytes = 16384L)
        )

        assertEquals(16384L, result.devicePageSizeBytes)
        assertTrue(result.formatSummary().contains("Kernel page size: 16 KiB (16384 bytes)"))
    }

    @Test
    fun inventoriesApkLibrariesAndNativeDirectoryLibrariesWithoutExtractingAnything() {
        val baseApk = createApk(
            "base.apk",
            coreLibraryHeader = arm64ElfHeader(),
            extraNativeLibraries = mapOf("libhelper.so" to arm64ElfHeader())
        )
        val splitApk = createApk(
            "split.apk",
            extraNativeLibraries = mapOf("libtransport.so" to arm64ElfHeader())
        )
        val nativeDirectory = temporaryFolder.newFolder("native-inventory")
        File(nativeDirectory, "libminecraftpe.so").writeBytes(createArm64SharedObject())
        File(nativeDirectory, "libhelper.so").writeBytes(createArm64SharedObject())
        val inspection = createInspection("1.21.80", listOf(baseApk, splitApk), nativeDirectory)
        val before = temporaryFolder.root.walkTopDown()
            .filter(File::isFile)
            .map { it.relativeTo(temporaryFolder.root).path }
            .toSet()

        val result = evaluate(inspection)
        val after = temporaryFolder.root.walkTopDown()
            .filter(File::isFile)
            .map { it.relativeTo(temporaryFolder.root).path }
            .toSet()

        assertEquals(setOf("libminecraftpe.so", "libhelper.so", "libtransport.so"),
            result.nativeLibraryInventory.apkLibraryNames.toSet())
        assertEquals(
            20L,
            result.nativeLibraryInventory.apkLibraries
                .first { it.name == "libtransport.so" }.sizeBytes
        )
        assertEquals(
            "split.apk",
            result.nativeLibraryInventory.apkLibraries.first { it.name == "libtransport.so" }.sourceApk
        )
        assertEquals(2, result.nativeLibraryInventory.inspectedLibraryCount)
        assertEquals(1, result.nativeLibraryInventory.apkOnlyLibraryCount)
        assertEquals(before, after)
        assertTrue(result.formatSummary().contains("APK-only libraries not extracted: 1"))
    }

    @Test
    fun inspectsStoredApkOnlyElfMetadataWithoutExtractingTheLibrary() {
        val apk = createStoredApk(
            name = "apk-only-core.apk",
            alignTo16Kb = true,
            entryName = "lib/arm64-v8a/libminecraftpe.so",
            payload = createArm64SharedObject()
        )
        val nativeDirectory = temporaryFolder.newFolder("apk-only-native-dir")
        val before = temporaryFolder.root.walkTopDown()
            .filter(File::isFile)
            .map { it.relativeTo(temporaryFolder.root).path }
            .toSet()

        val result = evaluate(createInspection(
            version = "1.21.80",
            apks = listOf(apk),
            nativeLibraryDirectory = nativeDirectory
        ))
        val after = temporaryFolder.root.walkTopDown()
            .filter(File::isFile)
            .map { it.relativeTo(temporaryFolder.root).path }
            .toSet()
        val entry = result.nativeLibraryInventory.apkLibraries.single()
        val metadata = requireNotNull(entry.elfMetadata)

        assertEquals("libminecraftpe.so", entry.name)
        assertEquals(listOf("liblog.so", "libandroid.so"), metadata.neededLibraries)
        assertEquals("libminecraftpe.so", metadata.soname)
        assertTrue(metadata.is16KbLoadSegmentAligned)
        assertTrue(metadata.is16KbRelroCompliant)
        assertEquals(metadata, result.nativeLibraryMetadata)
        assertEquals(1, result.nativeLibraryInventory.apkInspectedLibraryCount)
        assertEquals(0, result.nativeLibraryInventory.inspectedLibraryCount)
        assertEquals(1, result.nativeLibraryInventory.apkOnlyLibraryCount)
        assertEquals(before, after)
    }

    @Test
    fun rejectsElfProgramHeaderOffsetsOutsideStoredApkEntryBounds() {
        val malformedElf = createArm64SharedObject().apply {
            ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
                .putLong(32, (size + 0x100L))
        }
        val apk = createStoredApk(
            name = "apk-only-invalid-core.apk",
            alignTo16Kb = false,
            entryName = "lib/arm64-v8a/libminecraftpe.so",
            payload = malformedElf
        )
        val nativeDirectory = temporaryFolder.newFolder("invalid-apk-only-native-dir")

        val result = evaluate(createInspection(
            version = "1.21.80",
            apks = listOf(apk),
            nativeLibraryDirectory = nativeDirectory
        ))
        val entry = result.nativeLibraryInventory.apkLibraries.single()

        assertEquals(null, entry.elfMetadata)
        assertTrue(entry.elfInspectionFailure?.contains("program-header table") == true)
        assertTrue(result.blockers.any { it.code == "CORE_LIBRARY_ELF_METADATA_INVALID" })
    }

    @Test
    fun reportsUnalignedStoredNativeLibraryZipDataOffsetWithoutExtractingIt() {
        val apk = createStoredApk("stored-unaligned.apk", alignTo16Kb = false)
        val beforeLength = apk.length()

        val entry = evaluate(createInspection("1.21.80", listOf(apk)))
            .nativeLibraryInventory.apkLibraries.single()

        assertEquals(0, entry.compressionMethod)
        assertTrue(entry.dataOffsetBytes != null)
        assertFalse(entry.is16KbDataAligned == true)
        assertEquals(false, entry.is16KbDataAligned)
        assertEquals(beforeLength, apk.length())
    }

    @Test
    fun reportsSixteenKilobyteAlignedStoredNativeLibraryZipDataOffset() {
        val apk = createStoredApk("stored-aligned.apk", alignTo16Kb = true)

        val entry = evaluate(createInspection("1.21.80", listOf(apk)))
            .nativeLibraryInventory.apkLibraries.single()

        assertEquals(0, entry.compressionMethod)
        assertEquals(16_384L, entry.dataOffsetBytes)
        assertEquals(true, entry.is16KbDataAligned)
        assertEquals(null, entry.zipAlignmentFailure)
    }

    @Test
    fun doesNotApplyMmapAlignmentRequirementToCompressedNativeLibraries() {
        val apk = createApk(
            "compressed.apk",
            extraNativeLibraries = mapOf("libcompressed.so" to arm64ElfHeader())
        )

        val entry = evaluate(createInspection("1.21.80", listOf(apk)))
            .nativeLibraryInventory.apkLibraries.single()

        assertEquals(8, entry.compressionMethod)
        assertTrue(entry.dataOffsetBytes != null)
        assertEquals(null, entry.is16KbDataAligned)
        assertEquals(null, entry.elfMetadata)
        assertEquals(null, entry.elfInspectionFailure)
    }

    private fun createStoredApk(
        name: String,
        alignTo16Kb: Boolean,
        entryName: String = "lib/arm64-v8a/libstored.so",
        payload: ByteArray = arm64ElfHeader()
    ): File {
        val file = File(temporaryFolder.root, name)
        val entryNameBytes = entryName.toByteArray(Charsets.UTF_8)
        val extraLength = if (alignTo16Kb) {
            (16_384 - ((30 + entryNameBytes.size) % 16_384)) % 16_384
        } else {
            0
        }
        val localExtra = ByteArray(extraLength)
        if (extraLength >= 4) {
            localExtra[0] = 0xfe.toByte()
            localExtra[1] = 0xca.toByte()
            val extraPayloadLength = extraLength - 4
            localExtra[2] = (extraPayloadLength and 0xff).toByte()
            localExtra[3] = ((extraPayloadLength ushr 8) and 0xff).toByte()
        }
        val crc = java.util.zip.CRC32().apply { update(payload) }.value
        val entry = ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            size = payload.size.toLong()
            compressedSize = payload.size.toLong()
            this.crc = crc
            extra = localExtra.takeIf { it.isNotEmpty() }
        }

        ZipOutputStream(FileOutputStream(file)).use { zip ->
            zip.putNextEntry(entry)
            zip.write(payload)
            zip.closeEntry()
        }
        return file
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

    private fun createApk(
        name: String,
        coreLibraryHeader: ByteArray? = null,
        extraNativeLibraries: Map<String, ByteArray> = emptyMap()
    ): File {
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
            extraNativeLibraries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry("lib/arm64-v8a/$name"))
                zip.write(bytes)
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
