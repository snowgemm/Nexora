package com.snowgemm.nexora.runtime

import com.snowgemm.nexora.packages.BedrockSourceInspection
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

internal data class BedrockApkNativeLibraryEntry(
    val name: String,
    val sourceApk: String,
    val sizeBytes: Long?,
    val compressionMethod: Int?,
    val dataOffsetBytes: Long?,
    val is16KbDataAligned: Boolean?,
    val zipAlignmentFailure: String?,
    val elfMetadata: Elf64NativeLibraryReport?,
    val elfInspectionFailure: String?
)

internal data class BedrockNativeLibraryFileAudit(
    val name: String,
    val sizeBytes: Long,
    val metadata: Elf64NativeLibraryReport?,
    val failure: String?
)

internal data class BedrockNativeLibraryInventory(
    val apkLibraries: List<BedrockApkNativeLibraryEntry>,
    val nativeDirectoryLibraries: List<BedrockNativeLibraryFileAudit>,
    val apkScanFailures: List<String>,
    val apkAlignmentScanFailures: List<String>,
    val nativeDirectoryFailure: String?,
    val wasTruncated: Boolean
) {
    val apkLibraryNames: List<String>
        get() = apkLibraries.map { it.name }.distinct().sorted()

    val packageLibraryNames: Set<String>
        get() = (apkLibraryNames + nativeDirectoryLibraries.map { it.name }).toSet()

    val apkOnlyLibraryCount: Int
        get() = (apkLibraryNames.toSet() - nativeDirectoryLibraries.map { it.name }.toSet()).size

    val inspectedLibraryCount: Int
        get() = nativeDirectoryLibraries.count { it.metadata != null }

    val apkInspectedLibraryCount: Int
        get() = apkLibraries.count { it.elfMetadata != null }

    val apkElfInspectionFailureCount: Int
        get() = apkLibraries.count { it.elfInspectionFailure != null }

    val failedLibraryCount: Int
        get() = nativeDirectoryLibraries.count { it.failure != null }

    fun formatSummary(core: Elf64NativeLibraryReport?): String = buildString {
        appendLine("ARM64 library entries in base/split APKs: " + apkLibraries.size)
        appendLine("Unique ARM64 library names in APKs: " + apkLibraryNames.size)
        appendLine("Native-library files exposed by Android: " + nativeDirectoryLibraries.size)
        appendLine("ELF metadata inspected from nativeLibraryDir: " + inspectedLibraryCount)
        appendLine("ELF metadata inspected directly in stored APK entries: " + apkInspectedLibraryCount)
        appendLine("APK-only libraries not extracted: " + apkOnlyLibraryCount)
        if (apkElfInspectionFailureCount > 0) {
            appendLine("Stored APK ELF inspection failures: " + apkElfInspectionFailureCount)
            apkLibraries.filter { it.elfInspectionFailure != null }.take(5).forEach {
                appendLine("• " + it.name + " (" + it.sourceApk + "): " + it.elfInspectionFailure)
            }
        }
        val storedEntries = apkLibraries.filter { it.compressionMethod == 0 }
        val alignedStoredEntries = storedEntries.count { it.is16KbDataAligned == true }
        val unalignedStoredEntries = storedEntries.count { it.is16KbDataAligned == false }
        val unknownStoredEntries = storedEntries.size - alignedStoredEntries - unalignedStoredEntries
        appendLine("Stored ARM64 .so ZIP entries checked for 16 KiB data offset: " + storedEntries.size)
        appendLine(
            "Stored .so ZIP offsets: " + alignedStoredEntries + " aligned, " +
                unalignedStoredEntries + " unaligned, " + unknownStoredEntries + " unknown"
        )
        appendLine(
            "Compressed ARM64 .so entries (mmap data-offset alignment not applicable): " +
                apkLibraries.count { it.compressionMethod != null && it.compressionMethod != 0 }
        )
        val nativeNames = nativeDirectoryLibraries.map { it.name }.toSet()
        apkLibraries.filter { it.name !in nativeNames }.take(6).forEach { entry ->
            val size = entry.sizeBytes?.let { "$it bytes" } ?: "size unknown"
            val zipStatus = when {
                entry.zipAlignmentFailure != null -> "ZIP offset unknown: " + entry.zipAlignmentFailure
                entry.compressionMethod == 0 && entry.is16KbDataAligned == true ->
                    "stored at 16 KiB-aligned offset " + entry.dataOffsetBytes
                entry.compressionMethod == 0 && entry.is16KbDataAligned == false ->
                    "stored at unaligned offset " + entry.dataOffsetBytes
                entry.compressionMethod == 8 -> "deflated; direct mmap alignment not applicable"
                else -> "ZIP offset not classified"
            }
            appendLine("• " + entry.name + " (" + size + ") from " + entry.sourceApk + "; " + zipStatus)
        }
        if (failedLibraryCount > 0) {
            appendLine("Native-library ELF inspection failures: " + failedLibraryCount)
            nativeDirectoryLibraries.filter { it.failure != null }.take(5).forEach {
                appendLine("• " + it.name + ": " + it.failure)
            }
        }
        if (apkScanFailures.isNotEmpty()) {
            appendLine("APK native-library inventory incomplete: " + apkScanFailures.joinToString(", "))
        }
        if (apkAlignmentScanFailures.isNotEmpty()) {
            appendLine(
                "APK 16 KiB ZIP data-offset audit incomplete: " +
                    apkAlignmentScanFailures.joinToString(", ")
            )
        }
        nativeDirectoryFailure?.let {
            appendLine("Android nativeLibraryDir inventory unavailable: " + it)
        }
        if (wasTruncated) {
            appendLine("Native-library inventory reached the safety limit; additional entries were not inspected.")
        }

        if (core != null) {
            val provided = core.neededLibraries.filter { it in packageLibraryNames }
            val notInPackage = core.neededLibraries.filterNot { it in packageLibraryNames }
            fun compact(names: List<String>): String = when {
                names.isEmpty() -> "none"
                names.size <= 8 -> names.joinToString(", ")
                else -> names.take(8).joinToString(", ") + ", +" + (names.size - 8) + " more"
            }
            appendLine(
                "Core DT_NEEDED entries present in Minecraft package: " + compact(provided)
            )
            appendLine(
                "Core DT_NEEDED entries not listed in Minecraft package: " +
                    compact(notInPackage) + " (may be Android or vendor libraries; not resolved here)"
            )
        }
    }
}

/**
 * Inventories ARM64 shared libraries without extracting ZIP entries or copying APKs.
 * Detailed ELF metadata is read from nativeLibraryDir files and bounded STORED
 * APK entry regions; APK payloads are never extracted.
 */
internal object BedrockNativeLibraryInventoryScanner {
    private const val ARM64_APK_PREFIX = "lib/arm64-v8a/"
    private const val MAX_NATIVE_LIBRARY_COUNT = 512
    private const val MAX_APK_ENTRIES_PER_ARTIFACT = 100_000

    fun inspect(source: BedrockSourceInspection): BedrockNativeLibraryInventory {
        val apkLibraries = LinkedHashMap<String, BedrockApkNativeLibraryEntry>()
        val apkFailures = ArrayList<String>()
        var truncated = false

        val apkAlignmentFailures = ArrayList<String>()
        source.artifacts.forEach { artifact ->
            if (truncated) return@forEach
            val zipLayouts = try {
                BedrockNativeLibraryZipInspector.inspect(artifact.sourceFile)
            } catch (failure: IOException) {
                apkAlignmentFailures += artifact.sourceFile.name + ": " +
                    (failure.message ?: "ZIP data-offset inspection failed")
                emptyMap()
            } catch (failure: SecurityException) {
                apkAlignmentFailures += artifact.sourceFile.name + ": access denied"
                emptyMap()
            }
            try {
                ZipFile(artifact.sourceFile).use { apk ->
                    val entries = apk.entries()
                    var scannedEntries = 0
                    while (entries.hasMoreElements()) {
                        scannedEntries += 1
                        if (scannedEntries > MAX_APK_ENTRIES_PER_ARTIFACT) {
                            truncated = true
                            break
                        }
                        val entry = entries.nextElement()
                        if (entry.isDirectory || !entry.name.startsWith(ARM64_APK_PREFIX)) continue
                        val libraryName = entry.name.removePrefix(ARM64_APK_PREFIX)
                        if (libraryName.isBlank() ||
                            '/' in libraryName ||
                            !libraryName.endsWith(".so")
                        ) {
                            continue
                        }

                        val sourceLabel = artifact.splitName ?: "base"
                        val key = "$sourceLabel\u0000$libraryName"
                        if (key in apkLibraries) continue
                        if (apkLibraries.size >= MAX_NATIVE_LIBRARY_COUNT) {
                            truncated = true
                            break
                        }
                        val zipLayout = zipLayouts[entry.name]
                        val alignmentFailure = zipLayout?.failure
                            ?: if (zipLayout == null) {
                                "ZIP local-header layout was unavailable for this entry"
                            } else {
                                null
                            }
                        val elfAudit = if (
                            entry.method == 0 &&
                            zipLayout?.dataOffsetBytes != null
                        ) {
                            runCatching {
                                Elf64NativeLibraryInspector.inspectStoredApkEntry(
                                    artifact.sourceFile,
                                    zipLayout.dataOffsetBytes,
                                    entry.size
                                )
                            }
                        } else {
                            null
                        }
                        apkLibraries[key] = BedrockApkNativeLibraryEntry(
                            name = libraryName,
                            sourceApk = artifact.sourceFile.name,
                            sizeBytes = entry.size.takeIf { it >= 0L },
                            compressionMethod = entry.method.takeIf { it >= 0 },
                            dataOffsetBytes = zipLayout?.dataOffsetBytes,
                            is16KbDataAligned = zipLayout?.is16KbDataAligned,
                            zipAlignmentFailure = alignmentFailure,
                            elfMetadata = elfAudit?.getOrNull(),
                            elfInspectionFailure = elfAudit?.exceptionOrNull()?.message
                        )
                    }
                }
            } catch (failure: IOException) {
                apkFailures += artifact.sourceFile.name + ": " +
                    (failure.message ?: "ZIP inspection failed")
            } catch (failure: SecurityException) {
                apkFailures += artifact.sourceFile.name + ": access denied"
            }
        }

        var files: List<File> = emptyList()
        var directoryFailure: String? = null
        try {
            val directory = source.nativeLibraryDirectory?.canonicalFile
            files = when {
                directory == null -> emptyList()
                !directory.exists() -> emptyList()
                !directory.isDirectory -> {
                    directoryFailure = "nativeLibraryDir is not a directory"
                    emptyList()
                }
                else -> {
                    val listed = directory.listFiles()
                        ?: throw IOException("nativeLibraryDir could not be listed")
                    listed.asSequence()
                        .filter { it.isFile && it.name.endsWith(".so") }
                        .filter { runCatching { it.canonicalFile.parentFile == directory }.getOrDefault(false) }
                        .sortedBy { it.name }
                        .take(MAX_NATIVE_LIBRARY_COUNT + 1)
                        .toList()
                }
            }
        } catch (failure: IOException) {
            files = emptyList()
            directoryFailure = failure.message ?: "nativeLibraryDir inspection failed"
        } catch (failure: SecurityException) {
            files = emptyList()
            directoryFailure = "nativeLibraryDir access denied"
        }

        if (files.size > MAX_NATIVE_LIBRARY_COUNT) truncated = true
        val audits = files.take(MAX_NATIVE_LIBRARY_COUNT).map { file ->
            val result = runCatching { Elf64NativeLibraryInspector.inspect(file) }
            BedrockNativeLibraryFileAudit(
                name = file.name,
                sizeBytes = file.length(),
                metadata = result.getOrNull(),
                failure = result.exceptionOrNull()?.message
            )
        }

        return BedrockNativeLibraryInventory(
            apkLibraries = apkLibraries.values.toList(),
            nativeDirectoryLibraries = audits,
            apkScanFailures = apkFailures,
            apkAlignmentScanFailures = apkAlignmentFailures,
            nativeDirectoryFailure = directoryFailure,
            wasTruncated = truncated
        )
    }
}
