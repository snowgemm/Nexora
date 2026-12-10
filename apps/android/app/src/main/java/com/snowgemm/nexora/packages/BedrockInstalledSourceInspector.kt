package com.snowgemm.nexora.packages

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

private const val GOOGLE_PLAY_INSTALLER_PACKAGE_NAME = "com.android.vending"

internal data class BedrockSourceInputArtifact(
    val splitName: String?,
    val sourceFile: File
)

internal data class InstalledBedrockSource(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val lastUpdateTime: Long,
    val currentSignerSha256: Set<String>,
    val artifacts: List<BedrockSourceInputArtifact>,
    val nativeLibraryDirectory: File?,
    val installingPackageName: String? = null
)

internal fun interface InstalledBedrockSourceProvider {
    fun readInstalledSource(): InstalledBedrockSource
}

internal data class BedrockSourceArtifactReference(
    val splitName: String?,
    val sourceFile: File,
    val sizeBytes: Long
)

internal data class BedrockSourceInspection(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val lastUpdateTime: Long,
    val currentSignerSha256: Set<String>,
    val artifacts: List<BedrockSourceArtifactReference>,
    val nativeLibraryDirectoryAvailable: Boolean,
    val totalApkBytes: Long,
    val installingPackageName: String?,
    val nativeLibraryDirectory: File?
) {
    val googlePlayInstallerRecorded: Boolean
        get() = installingPackageName == GOOGLE_PLAY_INSTALLER_PACKAGE_NAME

    fun formatSummary(): String = buildString {
        appendLine("Installed Minecraft source inspected")
        appendLine("Version: ${versionName ?: "unknown"} • code $versionCode")
        appendLine("APK set: ${artifacts.size} files • ${formatByteCount(totalApkBytes)}")
        appendLine("Android recorded installer: ${installingPackageName ?: "unknown"}")
        appendLine(
            if (googlePlayInstallerRecorded) {
                "Google Play installer metadata: detected (provenance only)"
            } else {
                "Google Play installer metadata: not confirmed"
            }
        )
        appendLine("Installed package signer SHA-256 (Android-reported):")
        if (currentSignerSha256.isEmpty()) {
            appendLine("  unavailable")
        } else {
            currentSignerSha256.sorted().forEach { appendLine("  " + it) }
        }
        appendLine(
            "Signer fingerprint is diagnostic metadata only; it is not independently matched to a trusted Mojang publisher certificate."
        )
        appendLine("Installer metadata does not verify purchase or game entitlement.")
        appendLine("Additional APK storage used by Nexora: 0 bytes (no copy or download)")
        appendLine(
            if (nativeLibraryDirectoryAvailable) {
                "Android native-library directory: available"
            } else {
                "Android native-library directory: unavailable; runtime compatibility is not checked yet"
            }
        )
        append("This checks package metadata and APK readability only. It does not verify purchase/licensing, access Minecraft private data, or make the runtime launch-ready.")
    }

    private fun formatByteCount(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KiB", "MiB", "GiB")
        var value = bytes.toDouble()
        var unit = units[0]
        for (index in units.indices) {
            value /= 1024.0
            unit = units[index]
            if (value < 1024.0 || index == units.lastIndex) break
        }
        return String.format(Locale.ROOT, "%.1f %s", value, unit)
    }
}

/**
 * Inspects Android's installed package paths in place.
 *
 * It never copies APKs, extracts libraries, or reads the other app's private data.
 * Resolve the paths again before launch because Android can change them after a game update.
 */
internal class BedrockInstalledSourceInspector(
    private val sourceProvider: InstalledBedrockSourceProvider
) {
    fun inspect(): BedrockSourceInspection {
        val source = sourceProvider.readInstalledSource()
        if (source.packageName != BedrockInstallationDetector.PACKAGE_NAME) {
            throw IOException("Only the installed com.mojang.minecraftpe package is accepted as a Bedrock source.")
        }
        if (source.versionCode <= 0L || source.lastUpdateTime <= 0L) {
            throw IOException("Installed Minecraft version metadata is incomplete.")
        }
        if (source.currentSignerSha256.isEmpty() ||
            source.currentSignerSha256.any { !CERTIFICATE_DIGEST.matches(it) }
        ) {
            throw IOException("Android did not expose valid current signing-certificate metadata for Minecraft.")
        }
        if (source.artifacts.isEmpty() || source.artifacts.size > MAX_APK_COUNT) {
            throw IOException("The installed Minecraft package has an unsupported base/split APK count.")
        }

        val bases = source.artifacts.filter { it.splitName == null }
        if (bases.size != 1) {
            throw IOException("The installed Minecraft package must expose exactly one base APK.")
        }

        val splits = source.artifacts.filter { it.splitName != null }
        val splitNames = splits.map { it.splitName!! }
        if (splitNames.any { it.isBlank() } || splitNames.distinct().size != splitNames.size) {
            throw IOException("The installed Minecraft package exposes missing or duplicate split names.")
        }

        val orderedArtifacts = listOf(bases.single()) + splits.sortedBy { it.splitName }
        val canonicalPaths = HashSet<String>(orderedArtifacts.size)
        var totalBytes = 0L
        val references = orderedArtifacts.map { artifact ->
            val file = try {
                artifact.sourceFile.canonicalFile
            } catch (failure: IOException) {
                throw IOException("Android returned an invalid path for an installed Minecraft APK.", failure)
            }
            if (!canonicalPaths.add(file.path)) {
                throw IOException("The installed Minecraft base/split APK paths are not unique.")
            }
            if (!file.isFile || !file.canRead()) {
                throw IOException("Android did not provide a readable installed Minecraft APK: ${file.name}")
            }
            val size = file.length()
            if (size <= 0L || size > Long.MAX_VALUE - totalBytes) {
                throw IOException("An installed Minecraft APK is empty or the total APK size is invalid.")
            }
            try {
                FileInputStream(file).use { input ->
                    if (input.read() < 0) {
                        throw IOException("Installed Minecraft APK is empty: ${file.name}")
                    }
                }
            } catch (failure: IOException) {
                throw IOException("Nexora cannot read the installed Minecraft APK: ${file.name}", failure)
            }
            totalBytes += size
            BedrockSourceArtifactReference(artifact.splitName, file, size)
        }

        val nativeLibraryDirectoryAvailable = source.nativeLibraryDirectory?.let { directory ->
            runCatching { directory.canonicalFile }.getOrNull()?.let {
                it.isDirectory && it.canRead()
            } == true
        } == true

        return BedrockSourceInspection(
            packageName = source.packageName,
            versionName = source.versionName,
            versionCode = source.versionCode,
            lastUpdateTime = source.lastUpdateTime,
            currentSignerSha256 = source.currentSignerSha256,
            artifacts = references,
            nativeLibraryDirectoryAvailable = nativeLibraryDirectoryAvailable,
            totalApkBytes = totalBytes,
            installingPackageName = source.installingPackageName,
            nativeLibraryDirectory = source.nativeLibraryDirectory
        )
    }

    companion object {
        const val MAX_APK_COUNT = 20
        private val CERTIFICATE_DIGEST = Regex("[A-Fa-f0-9]{64}")
    }
}

/** Reads installed-package metadata only; it does not infer entitlement or read app-private game data. */
internal class AndroidInstalledBedrockSourceProvider(
    private val packageManager: PackageManager
) : InstalledBedrockSourceProvider {
    override fun readInstalledSource(): InstalledBedrockSource {
        val packageName = BedrockInstallationDetector.PACKAGE_NAME
        val packageInfo = try {
            packageManager.getInstalledPackageInfo(packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            throw IOException("Minecraft Bedrock is not installed in this Android profile.")
        }
        val applicationInfo = packageInfo.applicationInfo
            ?: throw IOException("Android did not expose Minecraft's installed application metadata.")
        val basePath = applicationInfo.sourceDir
            ?.takeIf(String::isNotBlank)
            ?: throw IOException("Android did not expose Minecraft's installed base APK path.")

        val splitPaths = applicationInfo.splitPublicSourceDirs
            ?.takeIf { it.isNotEmpty() }
            ?: applicationInfo.splitSourceDirs.orEmpty()
        val splitNames = packageInfo.splitNames.orEmpty()
        if (splitPaths.size != splitNames.size) {
            throw IOException("Android returned an incomplete Minecraft base/split APK list.")
        }

        val currentSigners = packageInfo.currentSignerFingerprints()
        val installingPackageName = packageManager.getInstallingPackageName(packageName)
        if (currentSigners.isEmpty()) {
            throw IOException("Android did not expose Minecraft's current signing certificate metadata.")
        }
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }

        val artifacts = ArrayList<BedrockSourceInputArtifact>(splitPaths.size + 1)
        artifacts += BedrockSourceInputArtifact(splitName = null, sourceFile = File(basePath))
        splitPaths.forEachIndexed { index, path ->
            if (path.isBlank()) {
                throw IOException("Android returned an empty path for an installed Minecraft split.")
            }
            artifacts += BedrockSourceInputArtifact(
                splitName = splitNames[index],
                sourceFile = File(path)
            )
        }

        val nativeLibraryDirectory = applicationInfo.nativeLibraryDir
            ?.takeIf(String::isNotBlank)
            ?.let(::File)

        return InstalledBedrockSource(
            packageName = packageInfo.packageName,
            versionName = packageInfo.versionName,
            versionCode = versionCode,
            lastUpdateTime = packageInfo.lastUpdateTime,
            currentSignerSha256 = currentSigners,
            artifacts = artifacts,
            nativeLibraryDirectory = nativeLibraryDirectory,
            installingPackageName = installingPackageName
        )
    }

    @Suppress("DEPRECATION")
    private fun PackageManager.getInstallingPackageName(packageName: String): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                getInstallSourceInfo(packageName).installingPackageName
            } else {
                getInstallerPackageName(packageName)
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun PackageManager.getInstalledPackageInfo(packageName: String): PackageInfo {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            getPackageInfo(packageName, flags)
        }
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.currentSignerFingerprints(): Set<String> {
        val currentSignatures: List<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = signingInfo
                ?: throw IOException("Android did not return installed Minecraft signing information.")
            info.apkContentsSigners.orEmpty().toList()
        } else {
            signatures.orEmpty().toList()
        }

        return currentSignatures.mapTo(LinkedHashSet()) { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).toHex()
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { byte ->
        "%02X".format(Locale.ROOT, byte.toInt() and 0xFF)
    }
}
