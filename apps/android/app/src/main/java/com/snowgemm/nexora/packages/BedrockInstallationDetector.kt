package com.snowgemm.nexora.packages

internal data class BedrockPackageMetadata(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long
)

internal sealed interface BedrockInstallationStatus {
    data class Installed(val metadata: BedrockPackageMetadata) : BedrockInstallationStatus
    object NotDetected : BedrockInstallationStatus
}

internal class BedrockInstallationDetector(
    private val packageLookup: (String) -> BedrockPackageMetadata?
) {
    fun detect(): BedrockInstallationStatus {
        val metadata = packageLookup(PACKAGE_NAME) ?: return BedrockInstallationStatus.NotDetected
        require(metadata.packageName == PACKAGE_NAME) {
            "Package lookup returned metadata for an unexpected application."
        }
        return BedrockInstallationStatus.Installed(metadata)
    }

    companion object {
        const val PACKAGE_NAME = "com.mojang.minecraftpe"
    }
}
