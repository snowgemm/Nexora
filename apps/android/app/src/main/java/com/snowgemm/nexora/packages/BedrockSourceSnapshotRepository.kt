package com.snowgemm.nexora.packages

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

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
    val artifacts: List<BedrockSourceInputArtifact>
)

internal fun interface InstalledBedrockSourceProvider {
    fun readInstalledSource(): InstalledBedrockSource
}

internal data class BedrockSourceArtifactSnapshot(
    val splitName: String?,
    val file: File,
    val sizeBytes: Long,
    val sha256: String
)

internal data class BedrockSourceSnapshot(
    val sourceId: String,
    val directory: File,
    val manifestFile: File,
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val artifacts: List<BedrockSourceArtifactSnapshot>,
    val totalSizeBytes: Long,
    val reusedExisting: Boolean
) {
    fun formatSummary(): String = buildString {
        appendLine("Local Bedrock source captured")
        appendLine("Version: " + (versionName ?: "unknown") + " • code " + versionCode)
        appendLine("APK files: " + artifacts.size + " • " + formatByteCount(totalSizeBytes))
        appendLine("Source ID: " + sourceId)
        appendLine(if (reusedExisting) "Existing verified snapshot reused." else "Snapshot stored in Nexora private storage.")
        append("This does not verify purchase/licensing or make the game launchable yet.")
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
 * Copies only the installed base/split APK files into Nexora's private storage.
 * This is a local source snapshot, not an entitlement or provenance check.
 */
internal class BedrockSourceSnapshotRepository(
    private val sourceProvider: InstalledBedrockSourceProvider,
    private val filesDir: File,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
    private val minimumFreeSpaceBytes: Long = MINIMUM_FREE_SPACE_BYTES
) {
    fun capture(
        cancellationCheck: () -> Unit = {},
        onProgress: (copiedBytes: Long, totalBytes: Long, currentFile: String) -> Unit = { _, _, _ -> }
    ): BedrockSourceSnapshot {
        cancellationCheck()
        if (maxTotalBytes <= 0L || minimumFreeSpaceBytes < 0L) {
            throw IOException("The source snapshot storage limits are invalid.")
        }

        val source = sourceProvider.readInstalledSource()
        val orderedInputs = validateAndOrder(source)
        var totalBytes = 0L
        orderedInputs.forEach { input ->
            val size = input.sourceFile.length()
            if (size <= 0L || size > maxTotalBytes - totalBytes) {
                throw IOException("Installed Minecraft APK files exceed the supported source snapshot size limit or contain an empty file.")
            }
            totalBytes += size
        }

        val canonicalFilesDir = filesDir.canonicalFile
        if (!canonicalFilesDir.isDirectory) {
            throw IOException("Nexora private storage is not available.")
        }
        val bedrockDirectory = ensureChildDirectory(canonicalFilesDir, "bedrock")
        val sourcesDirectory = ensureChildDirectory(bedrockDirectory, "sources")
        val requiredSpace = if (totalBytes > Long.MAX_VALUE - minimumFreeSpaceBytes) {
            throw IOException("The source snapshot exceeds the supported storage budget.")
        } else {
            totalBytes + minimumFreeSpaceBytes
        }
        val availableSpace = canonicalFilesDir.usableSpace
        if (availableSpace > 0L && availableSpace < requiredSpace) {
            throw IOException(
                "Not enough private storage: need " + formatByteCount(requiredSpace) +
                    ", have " + formatByteCount(availableSpace) + " available."
            )
        }

        val stagingDirectory = File(sourcesDirectory, ".staging-" + UUID.randomUUID())
        if (!stagingDirectory.mkdir()) {
            throw IOException("Could not create the private source staging directory.")
        }

        try {
            val copiedArtifacts = ArrayList<CopiedArtifact>(orderedInputs.size)
            var copiedBytes = 0L
            orderedInputs.forEachIndexed { index, input ->
                cancellationCheck()
                val fileName = if (index == 0) "base.apk" else {
                    "split-" + index.toString().padStart(3, '0') + ".apk"
                }
                val copied = copyAndHash(
                    input = input,
                    fileName = fileName,
                    stagingDirectory = stagingDirectory,
                    previouslyCopiedBytes = copiedBytes,
                    totalBytes = totalBytes,
                    cancellationCheck = cancellationCheck,
                    onProgress = onProgress
                )
                copiedArtifacts += copied
                copiedBytes += copied.sizeBytes
            }

            cancellationCheck()
            val afterCopy = sourceProvider.readInstalledSource()
            if (!sameInstalledSource(source, afterCopy)) {
                throw IOException("Minecraft changed while Nexora was copying its installed APK set. No snapshot was committed; try again.")
            }

            val sourceId = calculateSourceId(source, copiedArtifacts)
            val manifestContents = createManifest(source, sourceId, copiedArtifacts)
            writeDurably(File(stagingDirectory, MANIFEST_FILE_NAME), manifestContents)
            cancellationCheck()

            val destination = File(sourcesDirectory, sourceId)
            if (destination.exists()) {
                if (!verifyExistingSnapshot(destination, manifestContents, copiedArtifacts, cancellationCheck)) {
                    throw IOException("A source snapshot with the same ID already exists but failed integrity verification. It was not overwritten.")
                }
                stagingDirectory.deleteRecursively()
                return snapshotFrom(source, sourceId, destination, copiedArtifacts, totalBytes, reused = true)
            }

            if (!stagingDirectory.renameTo(destination)) {
                if (destination.exists() &&
                    verifyExistingSnapshot(destination, manifestContents, copiedArtifacts, cancellationCheck)
                ) {
                    stagingDirectory.deleteRecursively()
                    return snapshotFrom(source, sourceId, destination, copiedArtifacts, totalBytes, reused = true)
                }
                throw IOException("Could not atomically publish the completed Bedrock source snapshot.")
            }

            return snapshotFrom(source, sourceId, destination, copiedArtifacts, totalBytes, reused = false)
        } finally {
            if (stagingDirectory.exists()) stagingDirectory.deleteRecursively()
        }
    }

    private fun validateAndOrder(source: InstalledBedrockSource): List<BedrockSourceInputArtifact> {
        if (source.packageName != BedrockInstallationDetector.PACKAGE_NAME) {
            throw IOException("Only the installed com.mojang.minecraftpe package is accepted as a Bedrock source.")
        }
        if (source.versionCode <= 0L || source.lastUpdateTime <= 0L) {
            throw IOException("Installed Minecraft version metadata is incomplete.")
        }
        if (source.currentSignerSha256.isEmpty() ||
            source.currentSignerSha256.any { !CERTIFICATE_DIGEST.matches(it) }
        ) {
            throw IOException("Android did not expose a valid current signing-certificate fingerprint for Minecraft.")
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

        val canonicalPaths = source.artifacts.map { it.sourceFile.canonicalPath }
        if (canonicalPaths.distinct().size != canonicalPaths.size) {
            throw IOException("The installed Minecraft base/split paths are not unique.")
        }
        if (source.artifacts.any { !it.sourceFile.isFile || !it.sourceFile.canRead() }) {
            throw IOException("Android did not provide readable installed Minecraft APK files.")
        }

        return listOf(bases.single()) + splits.sortedBy { it.splitName }
    }

    private fun copyAndHash(
        input: BedrockSourceInputArtifact,
        fileName: String,
        stagingDirectory: File,
        previouslyCopiedBytes: Long,
        totalBytes: Long,
        cancellationCheck: () -> Unit,
        onProgress: (Long, Long, String) -> Unit
    ): CopiedArtifact {
        cancellationCheck()
        val sourceFile = input.sourceFile.canonicalFile
        val expectedLength = sourceFile.length()
        val originalModifiedTime = sourceFile.lastModified()
        if (expectedLength <= 0L) throw IOException("Installed source file is empty: $fileName")

        val destination = File(stagingDirectory, fileName)
        if (!destination.createNewFile()) throw IOException("Could not create a staged APK file.")
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        var lastReportedBytes = 0L
        val buffer = ByteArray(COPY_BUFFER_SIZE)

        FileInputStream(sourceFile).use { inputStream ->
            FileOutputStream(destination, false).use { outputStream ->
                while (true) {
                    cancellationCheck()
                    val read = inputStream.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    if (read.toLong() > expectedLength - copied) {
                        throw IOException("Installed APK changed size while being copied: $fileName")
                    }
                    outputStream.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    copied += read
                    if (copied - lastReportedBytes >= PROGRESS_REPORT_BYTES) {
                        onProgress(previouslyCopiedBytes + copied, totalBytes, fileName)
                        lastReportedBytes = copied
                    }
                }
                outputStream.fd.sync()
            }
        }

        if (copied != expectedLength ||
            sourceFile.length() != expectedLength ||
            sourceFile.lastModified() != originalModifiedTime
        ) {
            throw IOException("Installed APK changed during capture: $fileName")
        }
        if (destination.length() != copied) {
            throw IOException("Staged APK size verification failed: $fileName")
        }

        onProgress(previouslyCopiedBytes + copied, totalBytes, fileName)
        return CopiedArtifact(
            splitName = input.splitName,
            fileName = fileName,
            sizeBytes = copied,
            sha256 = digest.digest().toHex()
        )
    }

    private fun sameInstalledSource(
        first: InstalledBedrockSource,
        second: InstalledBedrockSource
    ): Boolean {
        if (first.packageName != second.packageName ||
            first.versionName != second.versionName ||
            first.versionCode != second.versionCode ||
            first.lastUpdateTime != second.lastUpdateTime ||
            first.currentSignerSha256 != second.currentSignerSha256 ||
            first.artifacts.size != second.artifacts.size
        ) return false

        return first.artifacts.zip(second.artifacts).all { (left, right) ->
            left.splitName == right.splitName &&
                left.sourceFile.canonicalPath == right.sourceFile.canonicalPath
        }
    }

    private fun calculateSourceId(
        source: InstalledBedrockSource,
        artifacts: List<CopiedArtifact>
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun addField(value: String) {
            digest.update(value.toByteArray(Charsets.UTF_8))
            digest.update(byteArrayOf(0))
        }

        addField(SCHEMA_VERSION.toString())
        addField(source.packageName)
        addField(source.versionName.orEmpty())
        addField(source.versionCode.toString())
        addField(source.lastUpdateTime.toString())
        source.currentSignerSha256.sorted().forEach(::addField)
        artifacts.forEach { artifact ->
            addField(artifact.splitName.orEmpty())
            addField(artifact.fileName)
            addField(artifact.sizeBytes.toString())
            addField(artifact.sha256)
        }
        return digest.digest().toHex().lowercase(Locale.ROOT)
    }

    private fun createManifest(
        source: InstalledBedrockSource,
        sourceId: String,
        artifacts: List<CopiedArtifact>
    ): String = buildString {
        appendLine("{")
        appendLine("  \"schemaVersion\": " + SCHEMA_VERSION + ",")
        appendLine("  \"sourceId\": " + jsonQuote(sourceId) + ",")
        appendLine("  \"packageName\": " + jsonQuote(source.packageName) + ",")
        appendLine("  \"versionName\": " + (source.versionName?.let(::jsonQuote) ?: "null") + ",")
        appendLine("  \"versionCode\": " + source.versionCode + ",")
        appendLine("  \"lastUpdateTime\": " + source.lastUpdateTime + ",")
        appendLine("  \"currentSignerSha256\": [" + source.currentSignerSha256.sorted().joinToString(", ") { jsonQuote(it) } + "],")
        appendLine("  \"artifacts\": [")
        artifacts.forEachIndexed { index, artifact ->
            appendLine("    {")
            appendLine("      \"splitName\": " + (artifact.splitName?.let(::jsonQuote) ?: "null") + ",")
            appendLine("      \"file\": " + jsonQuote(artifact.fileName) + ",")
            appendLine("      \"sizeBytes\": " + artifact.sizeBytes + ",")
            appendLine("      \"sha256\": " + jsonQuote(artifact.sha256))
            append("    }")
            if (index != artifacts.lastIndex) append(',')
            appendLine()
        }
        appendLine("  ],")
        appendLine("  \"verificationScope\": \"installed package metadata and local file hashes only; no purchase, license, or provenance verification\"")
        appendLine("}")
    }

    private fun verifyExistingSnapshot(
        directory: File,
        expectedManifest: String,
        artifacts: List<CopiedArtifact>,
        cancellationCheck: () -> Unit
    ): Boolean {
        val canonicalDirectory = directory.canonicalFile
        if (!canonicalDirectory.isDirectory ||
            canonicalDirectory.parentFile != directory.parentFile?.canonicalFile
        ) return false

        val manifest = File(canonicalDirectory, MANIFEST_FILE_NAME).canonicalFile
        if (manifest.parentFile != canonicalDirectory ||
            !manifest.isFile ||
            manifest.readText(Charsets.UTF_8) != expectedManifest
        ) return false

        for (artifact in artifacts) {
            cancellationCheck()
            val file = File(canonicalDirectory, artifact.fileName).canonicalFile
            if (file.parentFile != canonicalDirectory ||
                !file.isFile ||
                file.length() != artifact.sizeBytes ||
                sha256(file, cancellationCheck) != artifact.sha256
            ) return false
        }
        return true
    }

    private fun snapshotFrom(
        source: InstalledBedrockSource,
        sourceId: String,
        directory: File,
        artifacts: List<CopiedArtifact>,
        totalBytes: Long,
        reused: Boolean
    ) = BedrockSourceSnapshot(
        sourceId = sourceId,
        directory = directory,
        manifestFile = File(directory, MANIFEST_FILE_NAME),
        packageName = source.packageName,
        versionName = source.versionName,
        versionCode = source.versionCode,
        artifacts = artifacts.map { artifact ->
            BedrockSourceArtifactSnapshot(
                splitName = artifact.splitName,
                file = File(directory, artifact.fileName),
                sizeBytes = artifact.sizeBytes,
                sha256 = artifact.sha256
            )
        },
        totalSizeBytes = totalBytes,
        reusedExisting = reused
    )

    private fun ensureChildDirectory(parent: File, name: String): File {
        if (!parent.isDirectory) throw IOException("Private Bedrock storage directory is unavailable.")
        val canonicalParent = parent.canonicalFile
        val child = File(canonicalParent, name)
        if (!child.exists() && !child.mkdir()) {
            throw IOException("Could not create the private Bedrock source directory.")
        }
        val canonicalChild = child.canonicalFile
        if (!canonicalChild.isDirectory || canonicalChild.parentFile != canonicalParent) {
            throw IOException("Bedrock source storage escaped its private parent directory.")
        }
        return canonicalChild
    }

    private fun writeDurably(file: File, contents: String) {
        FileOutputStream(file, false).use { output ->
            output.write(contents.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
    }

    private fun sha256(file: File, cancellationCheck: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(COPY_BUFFER_SIZE)
            while (true) {
                cancellationCheck()
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private fun jsonQuote(value: String): String = buildString {
        append('"')
        value.forEach { character ->
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (character.code < 0x20) {
                        append("\\u")
                        append(character.code.toString(16).padStart(4, '0'))
                    } else {
                        append(character)
                    }
                }
            }
        }
        append('"')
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

    private data class CopiedArtifact(
        val splitName: String?,
        val fileName: String,
        val sizeBytes: Long,
        val sha256: String
    )

    private fun ByteArray.toHex(): String = joinToString("") { byte ->
        "%02X".format(Locale.ROOT, byte.toInt() and 0xFF)
    }

    companion object {
        const val MAX_APK_COUNT = 20
        const val MAX_TOTAL_BYTES = 3L * 1024 * 1024 * 1024
        private const val MINIMUM_FREE_SPACE_BYTES = 64L * 1024 * 1024
        private const val COPY_BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_REPORT_BYTES = 256L * 1024
        private const val SCHEMA_VERSION = 1
        private const val MANIFEST_FILE_NAME = "source-manifest.json"
        private val CERTIFICATE_DIGEST = Regex("[A-Fa-f0-9]{64}")
    }
}

/** Reads the installed package through PackageManager; it does not infer entitlement. */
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
        val splitPaths = applicationInfo.splitSourceDirs.orEmpty()
        val splitNames = packageInfo.splitNames.orEmpty()
        if (splitPaths.size != splitNames.size) {
            throw IOException("Android returned an incomplete Minecraft base/split APK list.")
        }

        val currentSigners = packageInfo.currentSignerFingerprints()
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

        return InstalledBedrockSource(
            packageName = packageInfo.packageName,
            versionName = packageInfo.versionName,
            versionCode = versionCode,
            lastUpdateTime = packageInfo.lastUpdateTime,
            currentSignerSha256 = currentSigners,
            artifacts = artifacts
        )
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
            if (info.hasMultipleSigners()) {
                info.apkContentsSigners.orEmpty().toList()
            } else {
                listOfNotNull(info.signingCertificateHistory.orEmpty().lastOrNull())
            }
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
