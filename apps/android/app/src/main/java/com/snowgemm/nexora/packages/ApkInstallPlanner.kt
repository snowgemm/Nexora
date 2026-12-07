package com.snowgemm.nexora.packages

internal data class ApkInstallSessionEntry(
    val sourceIndex: Int,
    val sessionName: String,
    val sizeBytes: Long,
    val sha256: String
)

internal data class ApkInstallSessionPlan(
    val packageName: String,
    val totalSizeBytes: Long,
    val entries: List<ApkInstallSessionEntry>
)

/**
 * Builds deterministic, installer-safe entry names from the already validated APK set.
 * Manifest split names are never used as filesystem paths.
 */
internal object ApkInstallPlanner {
    private val SHA256_PATTERN = Regex("[A-Fa-f0-9]{64}")

    fun create(
        report: ApkSplitSetReport,
        installedCurrentSignerSha256: Set<String>
    ): ApkInstallSessionPlan {
        if (!report.isConsistent) {
            throw IllegalArgumentException("APK set failed preflight validation.\n${report.formatSummary()}")
        }
        if (report.artifacts.isEmpty() || report.artifacts.size > ApkSplitSetValidator.MAX_APK_COUNT) {
            throw IllegalArgumentException("The APK set contains an unsupported number of files.")
        }

        val packageName = report.packageName?.takeIf(String::isNotBlank)
            ?: throw IllegalArgumentException("The APK set does not have one verified package name.")
        if (packageName != BedrockInstallationDetector.PACKAGE_NAME) {
            throw IllegalArgumentException(
                "Nexora updates only the official Minecraft Bedrock Android package."
            )
        }
        if (installedCurrentSignerSha256.isEmpty()) {
            throw IllegalArgumentException("Android did not expose the installed Minecraft signing certificate.")
        }
        val candidateSignerSets = report.artifacts.map { it.currentSignerSha256 }.distinct()
        if (candidateSignerSets.size != 1 || candidateSignerSets.single() != installedCurrentSignerSha256) {
            throw IllegalArgumentException(
                "The selected APK set is not signed by the same current certificate as the installed Minecraft Bedrock app."
            )
        }
        val baseIndices = report.artifacts.indices.filter { report.artifacts[it].splitName == null }
        if (baseIndices.size != 1) {
            throw IllegalArgumentException("The APK set must contain exactly one base APK.")
        }

        var totalBytes = 0L
        report.artifacts.forEach { artifact ->
            if (artifact.fileSizeBytes <= 0L) {
                throw IllegalArgumentException("${artifact.displayName} is empty.")
            }
            if (!SHA256_PATTERN.matches(artifact.fileSha256)) {
                throw IllegalArgumentException("${artifact.displayName} has invalid SHA-256 metadata.")
            }
            if (artifact.fileSizeBytes > ApkSplitSetValidator.MAX_TOTAL_BYTES - totalBytes) {
                throw IllegalArgumentException("The APK set exceeds the 3 GiB installation staging limit.")
            }
            totalBytes += artifact.fileSizeBytes
        }

        val baseIndex = baseIndices.single()
        val orderedIndices = buildList {
            add(baseIndex)
            addAll(
                report.artifacts.indices
                    .filter { it != baseIndex }
                    .sortedWith(
                        compareBy<Int> { report.artifacts[it].splitName.orEmpty() }
                            .thenBy { report.artifacts[it].displayName }
                    )
            )
        }

        val entries = orderedIndices.mapIndexed { position, sourceIndex ->
            ApkInstallSessionEntry(
                sourceIndex = sourceIndex,
                sessionName = if (sourceIndex == baseIndex) {
                    "base.apk"
                } else {
                    "split-${position.toString().padStart(4, '0')}.apk"
                },
                sizeBytes = report.artifacts[sourceIndex].fileSizeBytes,
                sha256 = report.artifacts[sourceIndex].fileSha256
            )
        }

        if (entries.map { it.sessionName }.distinct().size != entries.size) {
            throw IllegalArgumentException("The APK set could not be represented as unique installer entries.")
        }

        return ApkInstallSessionPlan(
            packageName = packageName,
            totalSizeBytes = totalBytes,
            entries = entries
        )
    }
}
