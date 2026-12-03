package com.snowgemm.nexora.runtime

import com.snowgemm.nexora.packages.BedrockSourceInspection
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

internal data class BedrockRuntimeDeviceProfile(
    val sdkInt: Int,
    val supportedAbis: List<String>,
    val pageSizeBytes: Long? = null
)

internal data class BedrockRuntimePreflightBlocker(
    val code: String,
    val message: String
)

internal data class BedrockRuntimePreflightResult(
    val candidateForHostedRuntimeCompatibilityTest: Boolean,
    val gameVersion: String?,
    val coreLibraryLocation: String?,
    val nativeLibraryMetadata: Elf64NativeLibraryReport?,
    val nativeLibraryAuditFailure: String?,
    val nativeLibraryInventory: BedrockNativeLibraryInventory,
    val devicePageSizeBytes: Long?,
    val blockers: List<BedrockRuntimePreflightBlocker>
) {
    fun formatSummary(): String = buildString {
        appendLine(
            if (candidateForHostedRuntimeCompatibilityTest) {
                "Hosted runtime baseline: candidate for compatibility testing"
            } else {
                "Hosted runtime baseline: blocked"
            }
        )
        appendLine("Minecraft version: " + (gameVersion ?: "unknown"))
        appendLine("Kernel page size: " + when (devicePageSizeBytes) {
            null -> "unknown"
            16_384L -> "16 KiB (16384 bytes)"
            4_096L -> "4 KiB (4096 bytes)"
            else -> devicePageSizeBytes.toString() + " bytes"
        })
        appendLine("ARM64 game core: " + (coreLibraryLocation ?: "not verified"))
        when {
            nativeLibraryMetadata != null -> {
                val metadata = nativeLibraryMetadata
                appendLine("ELF SONAME: " + (metadata.soname ?: "not declared"))
                val dependencies = metadata.neededLibraries
                val shownDependencies = dependencies.take(6).joinToString(", ")
                val dependencySummary = if (dependencies.isEmpty()) {
                    "none declared"
                } else {
                    shownDependencies + if (dependencies.size > 6) {
                        ", " + (dependencies.size - 6) + " more"
                    } else {
                        ""
                    }
                }
                appendLine("ELF DT_NEEDED inventory (not resolved or loaded): " + dependencySummary)
                appendLine(
                    "ELF 16 KiB PT_LOAD alignment: " +
                        if (metadata.is16KbLoadSegmentAligned) "aligned" else "not aligned"
                )
                appendLine(
                    "ELF minimum PT_LOAD p_align: " +
                        metadata.minimumLoadSegmentAlignmentBytes + " bytes"
                )
                appendLine("GNU_RELRO segments: " + metadata.relroSegmentCount)
                appendLine(
                    "16 KiB GNU_RELRO rule: " +
                        if (metadata.is16KbRelroCompliant) "compliant" else "not compliant"
                )
            }
            nativeLibraryAuditFailure != null ->
                appendLine("ELF metadata audit: failed (" + nativeLibraryAuditFailure + ")")
            else ->
                appendLine("ELF dependency/alignment audit: unavailable for APK-only library entries; no extraction was performed.")
        }
        appendLine(nativeLibraryInventory.formatSummary(nativeLibraryMetadata))
        blockers.forEach { appendLine("• " + it.message) }
        appendLine("This preflight does not verify package identity, purchase or game entitlement.")
        append("Not launch-ready: ELF inventory is not dependency-resolution proof; the version-specific runtime adapter and real-device validation are still missing. Play remains disabled.")
    }
}

/**
 * Read-only compatibility screening. It never loads or extracts game code.
 * Passing means only that the source/device are worth testing with a hosted runtime adapter.
 */
internal object BedrockRuntimePreflight {
    const val MIN_ANDROID_API = 28
    const val MIN_MINECRAFT_VERSION = "1.21.80"
    const val ARM64_ABI = "arm64-v8a"
    const val CORE_LIBRARY = "libminecraftpe.so"
    private const val CORE_LIBRARY_ENTRY = "lib/" + ARM64_ABI + "/" + CORE_LIBRARY
    private const val ELF_HEADER_SIZE = 20
    private const val ELF_CLASS_64 = 2
    private const val ELF_DATA_LITTLE_ENDIAN = 1
    private const val ELF_MACHINE_AARCH64 = 183

    private val versionPattern = Regex(
        "^(\\d+)\\.(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?(?:[-+].*)?$"
    )

    fun evaluate(
        inspection: BedrockSourceInspection,
        device: BedrockRuntimeDeviceProfile
    ): BedrockRuntimePreflightResult {
        val blockers = mutableListOf<BedrockRuntimePreflightBlocker>()

        if (device.sdkInt < MIN_ANDROID_API) {
            blockers += BedrockRuntimePreflightBlocker(
                "ANDROID_API_TOO_OLD",
                "Android API " + device.sdkInt + " is below the upstream ARM64 baseline API " + MIN_ANDROID_API + "."
            )
        }

        if (device.supportedAbis.none { it.equals(ARM64_ABI, ignoreCase = true) }) {
            blockers += BedrockRuntimePreflightBlocker(
                "ARM64_ABI_UNAVAILABLE",
                "This device does not report the required " + ARM64_ABI + " ABI."
            )
        }

        when (compareMinecraftVersion(inspection.versionName, MIN_MINECRAFT_VERSION)) {
            null -> blockers += BedrockRuntimePreflightBlocker(
                "MINECRAFT_VERSION_UNKNOWN",
                "Minecraft version is missing or cannot be parsed safely."
            )
            -1 -> blockers += BedrockRuntimePreflightBlocker(
                "MINECRAFT_VERSION_TOO_OLD",
                "Minecraft " + inspection.versionName + " is below the upstream baseline " + MIN_MINECRAFT_VERSION + "."
            )
        }

        val coreLibrary = findArm64CoreLibrary(inspection)
        when (coreLibrary.issue) {
            CoreLibraryIssue.NONE -> Unit
            CoreLibraryIssue.MISSING -> blockers += BedrockRuntimePreflightBlocker(
                "CORE_LIBRARY_MISSING",
                "Could not find " + CORE_LIBRARY + " in the installed ARM64 library directory or APK set."
            )
            CoreLibraryIssue.INVALID_ELF -> blockers += BedrockRuntimePreflightBlocker(
                "CORE_LIBRARY_NOT_ARM64_ELF",
                "A " + CORE_LIBRARY + " candidate was found, but its ELF header is not 64-bit little-endian AArch64."
            )
            CoreLibraryIssue.APK_SCAN_FAILED -> blockers += BedrockRuntimePreflightBlocker(
                "APK_SCAN_INCOMPLETE",
                "At least one installed APK could not be inspected as a ZIP archive; native-library detection is incomplete."
            )
        }

        val nativeLibraryAudit = coreLibrary.nativeLibraryFile?.let { library ->
            runCatching { Elf64NativeLibraryInspector.inspect(library) }
        }
        val nativeLibraryInventory = BedrockNativeLibraryInventoryScanner.inspect(inspection)
        val apkCoreAudit = nativeLibraryInventory.apkLibraries.firstOrNull {
            it.name == CORE_LIBRARY
        }
        val resolvedCoreMetadata = nativeLibraryAudit?.getOrNull() ?: apkCoreAudit?.elfMetadata
        val resolvedCoreAuditFailure = if (resolvedCoreMetadata == null) {
            nativeLibraryAudit?.exceptionOrNull()?.message ?: apkCoreAudit?.elfInspectionFailure
        } else {
            null
        }
        if (resolvedCoreAuditFailure != null) {
            blockers += BedrockRuntimePreflightBlocker(
                "CORE_LIBRARY_ELF_METADATA_INVALID",
                "The installed " + CORE_LIBRARY + " has invalid or incomplete ELF program/dynamic metadata: " +
                    resolvedCoreAuditFailure + "."
            )
        }

        return BedrockRuntimePreflightResult(
            candidateForHostedRuntimeCompatibilityTest = blockers.isEmpty(),
            gameVersion = inspection.versionName,
            coreLibraryLocation = coreLibrary.location,
            nativeLibraryMetadata = resolvedCoreMetadata,
            nativeLibraryAuditFailure = resolvedCoreAuditFailure,
            nativeLibraryInventory = nativeLibraryInventory,
            devicePageSizeBytes = device.pageSizeBytes?.takeIf { it > 0L },
            blockers = blockers
        )
    }

    private fun parseMinecraftVersion(version: String?): List<Int>? {
        val match = version?.trim()?.let(versionPattern::matchEntire) ?: return null
        return (1..4).map { index ->
            val token = match.groupValues[index]
            if (token.isEmpty()) 0 else token.toIntOrNull() ?: return null
        }
    }

    private fun compareMinecraftVersion(version: String?, minimum: String): Int? {
        val current = parseMinecraftVersion(version) ?: return null
        val required = parseMinecraftVersion(minimum) ?: return null
        for (index in 0..3) {
            val compared = current[index].compareTo(required[index])
            if (compared != 0) return compared
        }
        return 0
    }

    private fun findArm64CoreLibrary(inspection: BedrockSourceInspection): CoreLibraryScan {
        var invalidElfFound = false
        var apkScanFailed = false

        val nativeLibrary = inspection.nativeLibraryDirectory?.let { File(it, CORE_LIBRARY) }
        if (nativeLibrary != null && nativeLibrary.isFile && nativeLibrary.canRead()) {
            val valid = runCatching {
                FileInputStream(nativeLibrary).use(::isArm64Elf)
            }.getOrDefault(false)
            if (valid) {
                return CoreLibraryScan(nativeLibrary.absolutePath, nativeLibrary, CoreLibraryIssue.NONE)
            }
            invalidElfFound = true
        }

        for (artifact in inspection.artifacts) {
            try {
                ZipFile(artifact.sourceFile).use { apk ->
                    val entry = apk.getEntry(CORE_LIBRARY_ENTRY) ?: return@use
                    val valid = apk.getInputStream(entry).use(::isArm64Elf)
                    if (valid) {
                        return CoreLibraryScan(
                            artifact.sourceFile.name + "!/" + CORE_LIBRARY_ENTRY,
                            null,
                            CoreLibraryIssue.NONE
                        )
                    }
                    invalidElfFound = true
                }
            } catch (_: IOException) {
                apkScanFailed = true
            } catch (_: SecurityException) {
                apkScanFailed = true
            }
        }

        val issue = when {
            invalidElfFound -> CoreLibraryIssue.INVALID_ELF
            apkScanFailed -> CoreLibraryIssue.APK_SCAN_FAILED
            else -> CoreLibraryIssue.MISSING
        }
        return CoreLibraryScan(null, null, issue)
    }

    private fun isArm64Elf(input: InputStream): Boolean {
        val header = ByteArray(ELF_HEADER_SIZE)
        var offset = 0
        while (offset < header.size) {
            val count = input.read(header, offset, header.size - offset)
            if (count < 0) return false
            if (count == 0) {
                val singleByte = input.read()
                if (singleByte < 0) return false
                header[offset++] = singleByte.toByte()
            } else {
                offset += count
            }
        }

        val magicMatches = header[0] == 0x7f.toByte() &&
            header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() &&
            header[3] == 'F'.code.toByte()
        val classMatches = (header[4].toInt() and 0xFF) == ELF_CLASS_64
        val endiannessMatches = (header[5].toInt() and 0xFF) == ELF_DATA_LITTLE_ENDIAN
        val versionMatches = (header[6].toInt() and 0xFF) == 1
        val machine = (header[18].toInt() and 0xFF) or
            ((header[19].toInt() and 0xFF) shl 8)

        return magicMatches && classMatches && endiannessMatches && versionMatches &&
            machine == ELF_MACHINE_AARCH64
    }

    private data class CoreLibraryScan(
        val location: String?,
        val nativeLibraryFile: File?,
        val issue: CoreLibraryIssue
    )

    private enum class CoreLibraryIssue {
        NONE,
        MISSING,
        INVALID_ELF,
        APK_SCAN_FAILED
    }
}
