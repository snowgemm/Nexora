package com.snowgemm.nexora.packages

internal data class ApkSplitArtifact(
    val displayName: String,
    val packageName: String,
    val versionCode: Long,
    val splitName: String?,
    val configForSplit: String?,
    val isFeatureSplit: Boolean?,
    val currentSignerSha256: Set<String>,
    val fileSha256: String,
    val fileSizeBytes: Long,
    val nativeAbis: Set<String>,
    val signatureVerification: ApkSignatureVerification
)

internal enum class ApkSplitRole {
    BASE,
    FEATURE,
    CONFIGURATION,
    UNKNOWN_SPLIT
}

internal data class ApkSplitSetReport(
    val packageName: String?,
    val versionCode: Long?,
    val artifacts: List<ApkSplitArtifact>,
    val roles: Map<String, ApkSplitRole>,
    val errors: List<String>,
    val warnings: List<String>,
    val deviceCompatibleAbis: Set<String>
) {
    val isConsistent: Boolean
        get() = errors.isEmpty()

    fun formatSummary(): String = buildString {
        appendLine("APK set preflight — consistency checks only")
        appendLine("Result: " + if (isConsistent) "consistent candidate set" else "rejected")
        appendLine("Package: " + (packageName ?: "unavailable"))
        appendLine("Version code: " + (versionCode?.toString() ?: "unavailable"))
        appendLine("Selected APKs: " + artifacts.size)
        appendLine()
        artifacts.forEach { artifact ->
            val role = roles[artifact.displayName] ?: ApkSplitRole.UNKNOWN_SPLIT
            appendLine(artifact.displayName + " — " + role.name.lowercase().replace('_', ' '))
            appendLine("  split: " + (artifact.splitName ?: "(base)"))
            if (artifact.configForSplit != null) {
                appendLine("  configForSplit: " + artifact.configForSplit)
            }
            appendLine(
                "  ABI: " +
                    artifact.nativeAbis.sorted().joinToString().ifBlank { "none" }
            )
        }
        if (deviceCompatibleAbis.isNotEmpty()) {
            appendLine()
            appendLine("Device-compatible ABI(s): " + deviceCompatibleAbis.sorted().joinToString())
        }
        if (errors.isNotEmpty()) {
            appendLine()
            appendLine("Blocking issues:")
            errors.forEach { appendLine("• " + it) }
        }
        if (warnings.isNotEmpty()) {
            appendLine()
            appendLine("Warnings:")
            warnings.forEach { appendLine("• " + it) }
        }
        appendLine()
        append(
            "This preflight does not evaluate every split dependency or delivery rule, app provenance, " +
                "malware, licensing, or installability. Android PackageInstaller remains the final platform authority."
        )
    }
}

internal object ApkSplitSetValidator {
    const val MAX_APK_COUNT = 20
    const val MAX_TOTAL_BYTES = 3L * 1024 * 1024 * 1024

    fun validate(
        artifacts: List<ApkSplitArtifact>,
        deviceAbis: Set<String>
    ): ApkSplitSetReport {
        val errors = ArrayList<String>()
        val warnings = ArrayList<String>()
        val roles = LinkedHashMap<String, ApkSplitRole>()

        if (artifacts.isEmpty()) errors += "Select at least one APK."
        if (artifacts.size > MAX_APK_COUNT) {
            errors += "A set may contain at most $MAX_APK_COUNT APK files."
        }

        var totalBytes = 0L
        for (artifact in artifacts) {
            if (artifact.fileSizeBytes <= 0L) {
                errors += artifact.displayName + " is empty."
            } else if (artifact.fileSizeBytes > MAX_TOTAL_BYTES - totalBytes) {
                errors += "Selected APKs exceed the 3 GiB total staging limit."
                break
            } else {
                totalBytes += artifact.fileSizeBytes
            }
        }

        val packageNames = artifacts.map { it.packageName }.distinct()
        if (packageNames.size > 1) errors += "Selected APKs do not share one package name."
        val versions = artifacts.map { it.versionCode }.distinct()
        if (versions.size > 1) errors += "Selected APKs do not share one version code."

        val signerSets = artifacts.map { it.currentSignerSha256 }.distinct()
        if (artifacts.any { it.currentSignerSha256.isEmpty() }) {
            errors += "At least one APK has no readable current signing certificate metadata."
        } else if (signerSets.size > 1) {
            errors += "Selected APKs do not share the same current signing certificate set."
        }

        val duplicateDigests = artifacts.groupBy { it.fileSha256 }
            .filterValues { it.size > 1 }
            .keys
        if (duplicateDigests.isNotEmpty()) {
            errors += "The selection contains duplicate APK file content."
        }

        if (artifacts.any { it.signatureVerification == ApkSignatureVerification.FAILED }) {
            errors += "Android signature verification failed for at least one APK."
        }
        if (artifacts.any {
                it.signatureVerification == ApkSignatureVerification.UNAVAILABLE_ON_THIS_ANDROID_VERSION
            }
        ) {
            warnings += "This Android version exposes certificate metadata but not the API 36 verified-signing result."
        }

        val bases = artifacts.filter { it.splitName == null }
        if (artifacts.isNotEmpty() && bases.size != 1) {
            errors += "The set must contain exactly one base APK; found " + bases.size + "."
        }

        val splitArtifacts = artifacts.filter { it.splitName != null }
        val duplicateSplitNames = splitArtifacts.groupBy { it.splitName }
            .filterValues { it.size > 1 }
            .keys
        if (duplicateSplitNames.isNotEmpty()) {
            errors += "Duplicate split name(s): " + duplicateSplitNames.joinToString()
        }

        val knownSplitNames = splitArtifacts.mapNotNull { it.splitName }.toSet()
        for (artifact in artifacts) {
            val role = when {
                artifact.splitName == null -> ApkSplitRole.BASE
                artifact.isFeatureSplit == true -> ApkSplitRole.FEATURE
                artifact.isFeatureSplit == false || artifact.configForSplit != null ->
                    ApkSplitRole.CONFIGURATION
                else -> ApkSplitRole.UNKNOWN_SPLIT
            }
            roles[artifact.displayName] = role

            if (artifact.isFeatureSplit == true && artifact.configForSplit != null) {
                errors += artifact.displayName +
                    " is marked as a feature split but also declares configForSplit."
            }

            val target = artifact.configForSplit
            if (target != null && target != "base" && target !in knownSplitNames) {
                errors += artifact.displayName + " targets missing config split '" + target + "'."
            }
            if (artifact.splitName != null && role == ApkSplitRole.UNKNOWN_SPLIT) {
                warnings += artifact.displayName +
                    " has a split name but no explicit feature/configuration marker."
            }
        }

        val hasNativeCode = artifacts.any { it.nativeAbis.isNotEmpty() }
        val compatibleAbis = artifacts.flatMap { it.nativeAbis }.toSet()
            .intersect(deviceAbis)
        if (hasNativeCode && compatibleAbis.isEmpty()) {
            warnings += "No selected APK exposes a native ABI matching this device."
        }

        return ApkSplitSetReport(
            packageName = packageNames.singleOrNull(),
            versionCode = versions.singleOrNull(),
            artifacts = artifacts,
            roles = roles,
            errors = errors.distinct(),
            warnings = warnings.distinct(),
            deviceCompatibleAbis = compatibleAbis
        )
    }
}
