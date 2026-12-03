package com.snowgemm.nexora.runtime

import com.snowgemm.nexora.packages.BedrockSourceInspection
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

internal data class BedrockApkNativeLibraryEntry(
    val name: String,
    val sourceApk: String,
    val sizeBytes: Long?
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

    val failedLibraryCount: Int
        get() = nativeDirectoryLibraries.count { it.failure != null }

    fun formatSummary(core: Elf64NativeLibraryReport?): String = buildString {
        appendLine("ARM64 library entries in base/split APKs: " + apkLibraries.size)
        appendLine("Unique ARM64 library names in APKs: " + apkLibraryNames.size)
        appendLine("Native-library files exposed by Android: " + nativeDirectoryLibraries.size)
        appendLine("ELF metadata inspected: " + inspectedLibraryCount)
        appendLine("APK-only libraries not extracted for inspection: " + apkOnlyLibraryCount)
        val nativeNames = nativeDirectoryLibraries.map { it.name }.toSet()
        apkLibraries.filter { it.name !in nativeNames }.take(6).forEach { entry ->
            val size = entry.sizeBytes?.let { "$it bytes" } ?: "size unknown"
            appendLine("• " + entry.name + " (" + size + ") from " + entry.sourceApk)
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
 * Detailed ELF metadata is read only from regular files Android already exposes
 * through ApplicationInfo.nativeLibraryDir.
 */
internal object BedrockNativeLibraryInventoryScanner {
    private const val ARM64_APK_PREFIX = "lib/arm64-v8a/"
    private const val MAX_NATIVE_LIBRARY_COUNT = 512
    private const val MAX_APK_ENTRIES_PER_ARTIFACT = 100_000

    fun inspect(source: BedrockSourceInspection): BedrockNativeLibraryInventory {
        val apkLibraries = LinkedHashMap<String, BedrockApkNativeLibraryEntry>()
        val apkFailures = ArrayList<String>()
        var truncated = false

        source.artifacts.forEach { artifact ->
            if (truncated) return@forEach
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
                        apkLibraries[key] = BedrockApkNativeLibraryEntry(
                            name = libraryName,
                            sourceApk = artifact.sourceFile.name,
                            sizeBytes = entry.size.takeIf { it >= 0L }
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
            nativeDirectoryFailure = directoryFailure,
            wasTruncated = truncated
        )
    }
}
